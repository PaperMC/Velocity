/*
 * Copyright (C) 2018-2026 Velocity Contributors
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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.velocitypowered.api.plugin.PluginManager;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;
import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.connection.MinecraftConnection;
import com.velocitypowered.proxy.connection.backend.BackendConnectionPhase;
import com.velocitypowered.proxy.connection.backend.VelocityServerConnection;
import com.velocitypowered.proxy.event.VelocityEventManager;
import com.velocitypowered.proxy.protocol.StateRegistry;
import com.velocitypowered.proxy.protocol.packet.ClientSettingsPacket;
import com.velocitypowered.proxy.protocol.packet.PluginMessagePacket;
import com.velocitypowered.proxy.protocol.packet.ServerboundCookieResponsePacket;
import com.velocitypowered.proxy.protocol.packet.ServerboundCustomClickActionPacket;
import com.velocitypowered.proxy.util.VelocityChannelRegistrar;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.util.ReferenceCountUtil;
import net.kyori.adventure.key.Key;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ClientConfigSessionHandlerTest {

  private final ClientSettingsPacket settings = new ClientSettingsPacket();
  private VelocityServer server;
  private ConnectedPlayer player;
  private ClientConfigSessionHandler handler;

  @BeforeEach
  void setUp() {
    server = mock(VelocityServer.class);
    player = mock(ConnectedPlayer.class);
    handler = new ClientConfigSessionHandler(server, player);
  }

  @AfterEach
  void tearDown() {
    // nothing to clean up; each test manages its own ByteBufs
  }

  private ServerboundCustomClickActionPacket makePacket() {
    ByteBuf frame = Unpooled.buffer().writeByte(0);
    ServerboundCustomClickActionPacket pkt = new ServerboundCustomClickActionPacket();
    pkt.replace(frame.readRetainedSlice(frame.readableBytes()));
    return pkt;
  }

  @Test
  void handleForwardsToInFlightServer() {
    VelocityServerConnection inFlight = mock(VelocityServerConnection.class);
    MinecraftConnection backend = mock(MinecraftConnection.class);
    when(player.getConnectionInFlightOrConnectedServer()).thenReturn(inFlight);
    when(inFlight.getConnection()).thenReturn(backend);
    when(backend.getState()).thenReturn(StateRegistry.CONFIG);

    ServerboundCustomClickActionPacket pkt = makePacket();
    assertTrue(handler.handle(pkt));
    verify(backend).write(pkt);
    ReferenceCountUtil.release(pkt);
  }

  @Test
  void handleForwardsToConnectedServerWhenInFlightIsNull() {
    VelocityServerConnection connected = mock(VelocityServerConnection.class);
    MinecraftConnection backend = mock(MinecraftConnection.class);
    when(player.getConnectionInFlightOrConnectedServer()).thenReturn(connected);
    when(connected.getConnection()).thenReturn(backend);
    when(backend.getState()).thenReturn(StateRegistry.CONFIG);

    ServerboundCustomClickActionPacket pkt = makePacket();
    assertTrue(handler.handle(pkt));
    verify(backend).write(pkt);
    ReferenceCountUtil.release(pkt);
  }

  @Test
  void handleReturnsFalseWhenNoServer() {
    when(player.getConnectionInFlightOrConnectedServer()).thenReturn(null);

    ServerboundCustomClickActionPacket pkt = makePacket();
    assertFalse(handler.handle(pkt));
    ReferenceCountUtil.release(pkt);
  }

  @Test
  void handleGenericRetainsAndForwards() {
    VelocityServerConnection connected = mock(VelocityServerConnection.class);
    MinecraftConnection backend = mock(MinecraftConnection.class);
    BackendConnectionPhase phase = mock(BackendConnectionPhase.class);
    when(player.getConnectedServer()).thenReturn(connected);
    when(connected.getConnection()).thenReturn(backend);
    when(connected.getPhase()).thenReturn(phase);
    when(phase.consideredComplete()).thenReturn(true);

    ServerboundCustomClickActionPacket pkt = makePacket();
    int refBefore = pkt.refCnt();

    handler.handleGeneric(pkt);

    // retain() was called (+1) before write
    assertEquals(refBefore + 1, pkt.refCnt());
    verify(backend).write(pkt);
    ReferenceCountUtil.release(pkt);
  }

  @Test
  void forwardsSettingsArrivingAfterBackendConfigurationStarted() {
    MinecraftConnection connection = backend(StateRegistry.CONFIG);
    assertTrue(handler.handle(settings));
    verify(player).setClientSettings(settings);
    verify(connection).write(settings);
  }

  @Test
  void forwardsSettingsWhenBackendAlreadyEnteredPlay() {
    MinecraftConnection connection = backend(StateRegistry.PLAY);
    assertTrue(handler.handle(settings));
    verify(connection).write(settings);
  }

  @Test
  void doesNotSendConfigurationPacketsDuringBackendLogin() {
    MinecraftConnection connection = backend(StateRegistry.LOGIN);
    assertTrue(handler.handle(settings));
    verify(player).setClientSettings(settings);
    verify(connection, never()).write(settings);
  }

  @Nested
  class Reconfiguration {

    private final EmbeddedChannel client = new EmbeddedChannel();
    private final EmbeddedChannel backendChannel = new EmbeddedChannel();
    private final Key key = Key.key("test:settings");
    private final byte[] data = {1, 2, 3};

    @BeforeEach
    void connect() {
      when(server.getEventManager()).thenReturn(new VelocityEventManager(mock(PluginManager.class)));
      when(server.getChannelRegistrar()).thenReturn(new VelocityChannelRegistrar());
      when(player.getConnection()).thenReturn(new MinecraftConnection(client, server));
      selectBackend(new MinecraftConnection(backendChannel, server));
    }

    @AfterEach
    void disconnect() {
      client.finishAndReleaseAll();
      backendChannel.finishAndReleaseAll();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void forwardsPluginMessageToConnectedServer(boolean registered) {
      if (registered) {
        server.getChannelRegistrar().register(MinecraftChannelIdentifier.from(key));
      }
      sendPluginMessage();
      client.runPendingTasks();

      PluginMessagePacket forwarded = (PluginMessagePacket) backendChannel.outboundMessages().peek();
      assertNotNull(forwarded);
      assertEquals(key.asString(), forwarded.getChannel());
      assertArrayEquals(data, ByteBufUtil.getBytes(forwarded.content()));
      assertEquals(1, forwarded.refCnt());
    }

    @Test
    void forwardsCookieResponseToConnectedServer() {
      assertTrue(handler.handle(new ServerboundCookieResponsePacket(key, data)));
      client.runPendingTasks();

      ServerboundCookieResponsePacket response = backendChannel.readOutbound();
      assertNotNull(response);
      assertEquals(key, response.getKey());
      assertArrayEquals(data, response.getPayload());
    }

    @Test
    void dropsPendingMessagesWhenTheBackendChanges() {
      server.getChannelRegistrar().register(MinecraftChannelIdentifier.from(key));
      sendPluginMessage();
      assertTrue(handler.handle(new ServerboundCookieResponsePacket(key, data)));

      MinecraftConnection replacement = mock(MinecraftConnection.class);
      VelocityServerConnection inFlight = selectBackend(replacement);
      when(player.getConnectionInFlight()).thenReturn(inFlight);
      client.runPendingTasks();

      assertTrue(backendChannel.outboundMessages().isEmpty());
      verify(replacement, never()).write(any());
      assertTrue(client.config().isAutoRead());
    }

    private void sendPluginMessage() {
      PluginMessagePacket packet =
          new PluginMessagePacket(key.asString(), Unpooled.wrappedBuffer(data));
      try {
        assertTrue(handler.handle(packet));
      } finally {
        packet.release();
      }
    }
  }

  private MinecraftConnection backend(StateRegistry state) {
    MinecraftConnection connection = mock(MinecraftConnection.class);
    when(connection.getState()).thenReturn(state);
    selectBackend(connection);
    return connection;
  }

  private VelocityServerConnection selectBackend(MinecraftConnection connection) {
    VelocityServerConnection backend = mock(VelocityServerConnection.class);
    when(player.getConnectionInFlightOrConnectedServer()).thenReturn(backend);
    when(backend.getPlayer()).thenReturn(player);
    when(backend.getConnection()).thenReturn(connection);
    when(backend.ensureConnected()).thenReturn(connection);
    when(backend.isActive()).thenReturn(true);
    return backend;
  }
}
