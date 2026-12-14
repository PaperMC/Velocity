/*
 * Copyright (C) 2018-2023 Velocity Contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.velocitypowered.proxy.connection.client;

import static com.google.common.net.UrlEscapers.urlFormParameterEscaper;
import static com.velocitypowered.proxy.VelocityServer.GENERAL_GSON;
import static com.velocitypowered.proxy.connection.VelocityConstants.EMPTY_BYTE_ARRAY;
import static com.velocitypowered.proxy.crypto.EncryptionUtils.decryptRsa;
import static com.velocitypowered.proxy.crypto.EncryptionUtils.generateServerId;

import com.google.common.base.Preconditions;
import com.google.common.primitives.Longs;
import com.velocitypowered.api.event.connection.PreLoginEvent;
import com.velocitypowered.api.event.connection.PreLoginEvent.PreLoginComponentResult;
import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.api.proxy.crypto.IdentifiedKey;
import com.velocitypowered.api.util.GameProfile;
import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.connection.MinecraftConnection;
import com.velocitypowered.proxy.connection.MinecraftSessionHandler;
import com.velocitypowered.proxy.crypto.IdentifiedKeyImpl;
import com.velocitypowered.proxy.crypto.SessionKeyExchange;
import com.velocitypowered.proxy.crypto.SessionKeyExchange.SessionKeys;
import com.velocitypowered.proxy.protocol.StateRegistry;
import com.velocitypowered.proxy.protocol.netty.MinecraftDecoder;
import com.velocitypowered.proxy.protocol.packet.ClientboundApplyOptionsPacket;
import com.velocitypowered.proxy.protocol.packet.ConnectionOptions;
import com.velocitypowered.proxy.protocol.packet.EncryptionRequestPacket;
import com.velocitypowered.proxy.protocol.packet.EncryptionResponsePacket;
import com.velocitypowered.proxy.protocol.packet.LoginPluginResponsePacket;
import com.velocitypowered.proxy.protocol.packet.ServerLoginPacket;
import com.velocitypowered.proxy.protocol.packet.ServerboundOptionsAppliedPacket;
import com.velocitypowered.proxy.util.VelocityProperties;
import io.netty.buffer.ByteBuf;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Optional;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.checkerframework.checker.nullness.qual.MonotonicNonNull;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * Handles authenticating the player to Mojang's servers.
 */
public class InitialLoginSessionHandler implements MinecraftSessionHandler {

  private static final Logger logger = LogManager.getLogger(InitialLoginSessionHandler.class);
  private static final SecureRandom SECURE_RANDOM = new SecureRandom();
  // the server id in the 26.4+ key packet, which is also side A's name in the key derivation
  // (vanilla uses "server")
  private static final String KEY_EXCHANGE_SERVER_ID = "server";
  private static final String MOJANG_HASJOINED_URL =
      System.getProperty("mojang.sessionserver",
              "https://sessionserver.mojang.com/session/minecraft/hasJoined")
          .concat("?username=%s&serverId=%s");

  private final VelocityServer server;
  private final MinecraftConnection mcConnection;
  private final LoginInboundConnection inbound;
  private @MonotonicNonNull ServerLoginPacket login;
  private byte[] verify = EMPTY_BYTE_ARRAY;
  private LoginState currentState = LoginState.LOGIN_PACKET_EXPECTED;
  // 26.4+: X25519 key exchange; encryption waits until the client confirms ApplyOptions.
  private @Nullable KeyPair keyExchangePair;
  private long keyExchangeSalt;
  private @Nullable SessionKeys pendingSessionKeys;
  private @Nullable AuthSessionHandler pendingAuthSessionHandler;
  private final boolean forceKeyAuthentication;

  InitialLoginSessionHandler(VelocityServer server, MinecraftConnection mcConnection,
                             LoginInboundConnection inbound) {
    this.server = Preconditions.checkNotNull(server, "server");
    this.mcConnection = Preconditions.checkNotNull(mcConnection, "mcConnection");
    this.inbound = Preconditions.checkNotNull(inbound, "inbound");
    this.forceKeyAuthentication = VelocityProperties.readBoolean(
            "auth.forceSecureProfiles", server.getConfiguration().isForceKeyAuthentication());
  }

  @Override
  public boolean handle(ServerLoginPacket packet) {
    assertState(LoginState.LOGIN_PACKET_EXPECTED);
    this.currentState = LoginState.PRE_LOGIN_EVENT;
    IdentifiedKey playerKey = packet.getPlayerKey();
    if (playerKey != null) {
      if (playerKey.hasExpired()) {
        inbound.disconnect(
            Component.translatable("multiplayer.disconnect.invalid_public_key_signature"));
        return true;
      }

      boolean isKeyValid;
      if (playerKey.getKeyRevision() == IdentifiedKey.Revision.LINKED_V2
          && playerKey instanceof final IdentifiedKeyImpl keyImpl) {
        isKeyValid = keyImpl.internalAddHolder(packet.getHolderUuid());
      } else {
        isKeyValid = playerKey.isSignatureValid();
      }

      if (!isKeyValid) {
        inbound.disconnect(Component.translatable("multiplayer.disconnect.invalid_public_key"));
        return true;
      }
    } else if (mcConnection.getProtocolVersion().noLessThan(ProtocolVersion.MINECRAFT_1_19)
        && forceKeyAuthentication
        && mcConnection.getProtocolVersion().lessThan(ProtocolVersion.MINECRAFT_1_19_3)) {
      inbound.disconnect(Component.translatable("multiplayer.disconnect.missing_public_key"));
      return true;
    }
    inbound.setPlayerKey(playerKey);
    this.login = packet;

    final PreLoginEvent event = new PreLoginEvent(inbound, login.getUsername(), login.getHolderUuid());
    server.getEventManager().fire(event).thenRunAsync(() -> {
      if (mcConnection.isClosed()) {
        // The player was disconnected
        return;
      }

      PreLoginComponentResult result = event.getResult();
      Optional<Component> disconnectReason = result.getReasonComponent();
      if (disconnectReason.isPresent()) {
        // The component is guaranteed to be provided if the connection was denied.
        inbound.disconnect(disconnectReason.get());
        return;
      }

      this.currentState = LoginState.LOGIN_PLUGIN_MESSAGES;
      inbound.loginEventFired(() -> {
        if (mcConnection.isClosed()) {
          // The player was disconnected
          return;
        }

        mcConnection.eventLoop().execute(() -> {
          if (!result.isForceOfflineMode()
              && (server.getConfiguration().isOnlineMode() || result.isOnlineModeAllowed())) {
            // Request encryption.
            EncryptionRequestPacket request = generateEncryptionRequest();
            if (mcConnection.getProtocolVersion().lessThan(ProtocolVersion.MINECRAFT_26_4)) {
              this.verify = Arrays.copyOf(request.getVerifyToken(), 4);
            }
            mcConnection.write(request);
            this.currentState = LoginState.ENCRYPTION_REQUEST_SENT;
          } else {
            mcConnection.setActiveSessionHandler(StateRegistry.LOGIN,
                new AuthSessionHandler(server, inbound,
                    GameProfile.forOfflinePlayer(login.getUsername()), false, null));
          }
        });
      });
    }, mcConnection.eventLoop()).exceptionally((ex) -> {
      logger.error("Exception in pre-login stage", ex);
      return null;
    });

    return true;
  }

  @Override
  public boolean handle(LoginPluginResponsePacket packet) {
    this.inbound.handleLoginPluginResponse(packet);
    return true;
  }

  @Override
  public boolean handle(EncryptionResponsePacket packet) {
    assertState(LoginState.ENCRYPTION_REQUEST_SENT);
    this.currentState = LoginState.AUTHENTICATING;
    ServerLoginPacket login = this.login;
    if (login == null) {
      throw new IllegalStateException("No ServerLogin packet received yet.");
    }

    try {
      final String serverId;
      if (mcConnection.getProtocolVersion().noLessThan(ProtocolVersion.MINECRAFT_26_4)) {
        serverId = handleKeyExchange(packet, login);
      } else {
        serverId = handleRsaEncryptionResponse(packet);
      }

      String playerIp = ((InetSocketAddress) mcConnection.getRemoteAddress()).getHostString();
      String url = String.format(MOJANG_HASJOINED_URL,
          urlFormParameterEscaper().escape(login.getUsername()), serverId);

      if (server.getConfiguration().shouldPreventClientProxyConnections()) {
        url += "&ip=" + urlFormParameterEscaper().escape(playerIp);
      }

      final HttpRequest httpRequest = HttpRequest.newBuilder()
              .setHeader("User-Agent",
                      server.getVersion().getName() + "/" + server.getVersion().getVersion())
              .uri(URI.create(url))
              .build();
      //noinspection resource
      final HttpClient httpClient = server.createHttpClient();
      httpClient.sendAsync(httpRequest, HttpResponse.BodyHandlers.ofString())
          .whenCompleteAsync((response, throwable) -> {
            if (mcConnection.isClosed()) {
              // The player disconnected after we authenticated them.
              return;
            }

            if (throwable != null) {
              logger.error("Unable to authenticate player", throwable);
              inbound.disconnect(Component.translatable("multiplayer.disconnect.authservers_down"));
              return;
            }

            if (response.statusCode() == 200) {
              final GameProfile profile = GENERAL_GSON.fromJson(response.body(),
                  GameProfile.class);
              // Not so fast, now we verify the public key for 1.19.1+
              if (inbound.getIdentifiedKey() != null
                  && inbound.getIdentifiedKey().getKeyRevision() == IdentifiedKey.Revision.LINKED_V2
                  && inbound.getIdentifiedKey() instanceof final IdentifiedKeyImpl key) {
                if (!key.internalAddHolder(profile.getId())) {
                  inbound.disconnect(
                      Component.translatable("multiplayer.disconnect.invalid_public_key"));
                }
              }
              // All went well, initialize the session.
              final AuthSessionHandler authSessionHandler =
                  new AuthSessionHandler(server, inbound, profile, true, serverId);
              if (pendingSessionKeys != null) {
                // 26.4+: ask the client to switch encryption on and wait for its confirmation.
                pendingAuthSessionHandler = authSessionHandler;
                currentState = LoginState.APPLY_OPTIONS_SENT;
                mcConnection.write(new ClientboundApplyOptionsPacket(ConnectionOptions.ENCRYPTION));
              } else {
                mcConnection.setActiveSessionHandler(StateRegistry.LOGIN, authSessionHandler);
              }
            } else if (response.statusCode() == 204) {
              // Apparently an offline-mode user logged onto this online-mode proxy.
              inbound.disconnect(
                  Component.translatable("velocity.error.online-mode-only", NamedTextColor.RED));
            } else {
              // Something else went wrong
              logger.error(
                  "Got an unexpected error code {} whilst contacting Mojang to log in {} ({})",
                  response.statusCode(), login.getUsername(), playerIp);
              inbound.disconnect(Component.translatable("multiplayer.disconnect.authservers_down"));
            }
          }, mcConnection.eventLoop())
          .whenComplete((ignored, throwable) -> {
            httpClient.close();
          });
    } catch (GeneralSecurityException e) {
      logger.error("Unable to enable encryption", e);
      mcConnection.close(true);
    }
    return true;
  }

  @Override
  public boolean handle(ServerboundOptionsAppliedPacket packet) {
    assertState(LoginState.APPLY_OPTIONS_SENT);
    SessionKeys sessionKeys = pendingSessionKeys;
    AuthSessionHandler authSessionHandler = pendingAuthSessionHandler;
    if (mcConnection.isClosed() || sessionKeys == null || authSessionHandler == null) {
      return true;
    }
    this.currentState = LoginState.OPTIONS_APPLIED;
    this.pendingSessionKeys = null;
    this.pendingAuthSessionHandler = null;

    try {
      // OptionsApplied was the client's last plaintext packet. The client sends nothing else
      // until we answer, so no encrypted bytes can be buffered behind it yet.
      mcConnection.enableEncryption(sessionKeys);
    } catch (GeneralSecurityException e) {
      logger.error("Unable to enable encryption", e);
      mcConnection.close(true);
      return true;
    }
    mcConnection.setActiveSessionHandler(StateRegistry.LOGIN, authSessionHandler);
    return true;
  }

  private String handleRsaEncryptionResponse(EncryptionResponsePacket packet)
      throws GeneralSecurityException {
    if (verify.length == 0) {
      throw new IllegalStateException("No EncryptionRequest packet sent yet.");
    }

    KeyPair serverKeyPair = server.getServerKeyPair();
    if (inbound.getIdentifiedKey() != null) {
      IdentifiedKey playerKey = inbound.getIdentifiedKey();
      if (!playerKey.verifyDataSignature(packet.getVerifyToken(), verify,
          Longs.toByteArray(packet.getSalt()))) {
        throw new IllegalStateException("Invalid client public signature.");
      }
    } else {
      byte[] decryptedVerifyToken = decryptRsa(serverKeyPair, packet.getVerifyToken());
      if (!MessageDigest.isEqual(verify, decryptedVerifyToken)) {
        throw new IllegalStateException("Unable to successfully decrypt the verification token.");
      }
    }

    byte[] decryptedSharedSecret = decryptRsa(serverKeyPair, packet.getSharedSecret());

    // Go ahead and enable encryption. Once the client sends EncryptionResponse, encryption
    // is enabled.
    mcConnection.enableEncryption(decryptedSharedSecret);
    return generateServerId(decryptedSharedSecret, serverKeyPair.getPublic());
  }

  // 26.4+: derive the session keys, check the client's signature over the key exchange and keep
  // the keys until the client has confirmed ApplyOptions.
  private String handleKeyExchange(EncryptionResponsePacket packet, ServerLoginPacket login)
      throws GeneralSecurityException {
    KeyPair keyPair = this.keyExchangePair;
    if (keyPair == null) {
      throw new IllegalStateException("No EncryptionRequest packet sent yet.");
    }
    this.keyExchangePair = null;

    SessionKeys keys = SessionKeyExchange.deriveServerSide(keyPair, KEY_EXCHANGE_SERVER_ID,
        SessionKeyExchange.parsePublicKey(packet.getPublicKey()), login.getUsername(),
        mcConnection.getProtocolVersion().getProtocol(), keyExchangeSalt, true);
    if (!MessageDigest.isEqual(keys.integrityDigest(), packet.getSignature())) {
      throw new IllegalStateException("Invalid key exchange signature.");
    }
    this.pendingSessionKeys = keys;
    return keys.serverId();
  }

  private EncryptionRequestPacket generateEncryptionRequest() {
    if (mcConnection.getProtocolVersion().noLessThan(ProtocolVersion.MINECRAFT_26_4)) {
      KeyPair keyPair = SessionKeyExchange.generateKeyPair(SECURE_RANDOM);
      this.keyExchangePair = keyPair;
      this.keyExchangeSalt = SECURE_RANDOM.nextLong();

      EncryptionRequestPacket request = new EncryptionRequestPacket();
      request.setServerId(KEY_EXCHANGE_SERVER_ID);
      request.setPublicKey(keyPair.getPublic().getEncoded());
      request.setSalt(keyExchangeSalt);
      return request;
    }

    byte[] verify = new byte[4];
    SECURE_RANDOM.nextBytes(verify);

    EncryptionRequestPacket request = new EncryptionRequestPacket();
    request.setPublicKey(server.getServerKeyPair().getPublic().getEncoded());
    request.setVerifyToken(verify);
    return request;
  }

  @Override
  public void handleUnknown(ByteBuf buf) {
    mcConnection.close(true);
  }

  @Override
  public void disconnected() {
    this.inbound.cleanup();
  }

  @Override
  public String toString() {
    return "InitialLoginSessionHandler[" + currentState
        + (login == null ? "" : ", player " + login.getUsername()) + "]";
  }

  private void assertState(LoginState expectedState) {
    if (this.currentState != expectedState) {
      if (MinecraftDecoder.DEBUG) {
        logger.error("{} Received an unexpected packet requiring state {}, but we are in {}",
            inbound,
            expectedState, this.currentState);
      }
      mcConnection.close(true);
    }
  }

  private enum LoginState {
    LOGIN_PACKET_EXPECTED,
    PRE_LOGIN_EVENT,
    LOGIN_PLUGIN_MESSAGES,
    ENCRYPTION_REQUEST_SENT,
    AUTHENTICATING,
    APPLY_OPTIONS_SENT, // 26.4+
    OPTIONS_APPLIED // 26.4+
  }
}
