/*
 * Copyright (C) 2026 Velocity Contributors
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.velocitypowered.api.network.HandshakeIntent;
import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.api.util.GameProfile;
import com.velocitypowered.api.util.ServerLink;
import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.connection.ConnectionTypes;
import com.velocitypowered.proxy.connection.MinecraftConnection;
import com.velocitypowered.proxy.protocol.StateRegistry;
import com.velocitypowered.proxy.protocol.packet.chat.ComponentHolder;
import com.velocitypowered.proxy.protocol.packet.config.ClientboundServerLinksPacket;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ConnectedPlayerServerLinksTest {

  private static final ProtocolVersion VERSION = ProtocolVersion.MINECRAFT_1_21;
  private static final ServerLink WEBSITE =
      ServerLink.serverLink(ServerLink.Type.WEBSITE, "https://example.com");
  private static final ServerLink DISCORD =
      ServerLink.serverLink(Component.text("Discord"), "https://discord.example.com");

  private MinecraftConnection connection;
  private ConnectedPlayer player;

  @BeforeEach
  void setUp() {
    connection = mock(MinecraftConnection.class);
    when(connection.getProtocolVersion()).thenReturn(VERSION);
    when(connection.getType()).thenReturn(ConnectionTypes.VANILLA);
    when(connection.getState()).thenReturn(StateRegistry.PLAY);

    final VelocityServer server = mock(VelocityServer.class);
    player = new ConnectedPlayer(server,
        new GameProfile(UUID.randomUUID(), "TestPlayer", List.of()),
        connection, null, null, false, HandshakeIntent.LOGIN, null);
  }

  @Test
  void startsWithoutServerLinks() {
    assertTrue(player.getServerLinks().isEmpty());
  }

  @Test
  void setServerLinksUpdatesGetterAndSendsPacket() {
    player.setServerLinks(List.of(WEBSITE, DISCORD));

    assertEquals(List.of(WEBSITE, DISCORD), player.getServerLinks());

    final ArgumentCaptor<ClientboundServerLinksPacket> captor =
        ArgumentCaptor.forClass(ClientboundServerLinksPacket.class);
    verify(connection).write(captor.capture());
    final List<ClientboundServerLinksPacket.ServerLink> sent =
        captor.getValue().getServerLinks();
    assertEquals(2, sent.size());

    assertEquals(ServerLink.Type.WEBSITE.ordinal(), sent.get(0).id());
    assertNull(sent.get(0).displayName());
    assertEquals("https://example.com", sent.get(0).url());

    assertEquals(-1, sent.get(1).id());
    assertEquals(Component.text("Discord"), sent.get(1).displayName().getComponent());
    assertEquals("https://discord.example.com", sent.get(1).url());
  }

  @Test
  void getterReturnsAnImmutableSnapshot() {
    final List<ServerLink> input = new ArrayList<>();
    input.add(WEBSITE);
    player.setServerLinks(input);

    final List<ServerLink> snapshot = player.getServerLinks();
    input.add(DISCORD);

    assertEquals(List.of(WEBSITE), snapshot);
    assertEquals(List.of(WEBSITE), player.getServerLinks());
    assertThrows(UnsupportedOperationException.class, () -> snapshot.add(DISCORD));
  }

  @Test
  void pluginsCanAppendToTheCurrentLinks() {
    player.setServerLinks(List.of(WEBSITE));

    final List<ServerLink> updated = new ArrayList<>(player.getServerLinks());
    updated.add(DISCORD);
    player.setServerLinks(updated);

    assertEquals(List.of(WEBSITE, DISCORD), player.getServerLinks());
  }

  @Test
  void failedSetServerLinksKeepsThePreviousLinks() {
    player.setServerLinks(List.of(WEBSITE));
    when(connection.getState()).thenReturn(StateRegistry.LOGIN);

    assertThrows(IllegalStateException.class, () -> player.setServerLinks(List.of(DISCORD)));
    assertEquals(List.of(WEBSITE), player.getServerLinks());
  }

  @Test
  void setServerLinksRejectsVersionBefore1_21() {
    player.setServerLinks(List.of(WEBSITE));
    when(connection.getProtocolVersion()).thenReturn(ProtocolVersion.MINECRAFT_1_20_5);

    assertThrows(IllegalArgumentException.class, () -> player.setServerLinks(List.of(DISCORD)));
    assertEquals(List.of(WEBSITE), player.getServerLinks());
  }

  @Test
  void backendPacketReplacesTrackedLinks() {
    player.setServerLinks(List.of(WEBSITE));

    final ClientboundServerLinksPacket packet = new ClientboundServerLinksPacket(List.of(
        new ClientboundServerLinksPacket.ServerLink(
            ServerLink.Type.FORUMS.ordinal(), null, "https://forums.example.com"),
        new ClientboundServerLinksPacket.ServerLink(-1,
            new ComponentHolder(VERSION, Component.text("Support")),
            "https://support.example.com")));

    player.setServerLinksFromBackend(packet);

    final List<ServerLink> links = player.getServerLinks();
    assertEquals(2, links.size());
    assertEquals(Optional.of(ServerLink.Type.FORUMS), links.get(0).getBuiltInType());
    assertEquals(URI.create("https://forums.example.com"), links.get(0).getUrl());
    assertEquals(Optional.of(Component.text("Support")), links.get(1).getCustomLabel());
    assertEquals(URI.create("https://support.example.com"), links.get(1).getUrl());
  }

  @Test
  void backendPacketReplacesProxyLinksWithAnEmptyList() {
    player.setServerLinks(List.of(WEBSITE));

    player.setServerLinksFromBackend(new ClientboundServerLinksPacket(List.of()));

    assertTrue(player.getServerLinks().isEmpty());
  }

  @Test
  void backendPacketIsNotTrackedBefore1_21() {
    when(connection.getProtocolVersion()).thenReturn(ProtocolVersion.MINECRAFT_1_20_5);

    player.setServerLinksFromBackend(new ClientboundServerLinksPacket(List.of(
        new ClientboundServerLinksPacket.ServerLink(
            ServerLink.Type.WEBSITE.ordinal(), null, "https://example.com"))));

    assertTrue(player.getServerLinks().isEmpty());
  }

  @Test
  void backendPacketSkipsLinksThatCannotBeRepresentedByTheApi() {
    final ClientboundServerLinksPacket packet = new ClientboundServerLinksPacket(List.of(
        new ClientboundServerLinksPacket.ServerLink(999, null, "https://unknown.example.com"),
        new ClientboundServerLinksPacket.ServerLink(-1, null, "https://unnamed.example.com"),
        new ClientboundServerLinksPacket.ServerLink(
            ServerLink.Type.NEWS.ordinal(), null, "not a valid uri"),
        new ClientboundServerLinksPacket.ServerLink(
            ServerLink.Type.STATUS.ordinal(), null, "https://status.example.com")));

    player.setServerLinksFromBackend(packet);

    final List<ServerLink> links = player.getServerLinks();
    assertEquals(1, links.size());
    assertEquals(Optional.of(ServerLink.Type.STATUS), links.get(0).getBuiltInType());
    assertEquals(URI.create("https://status.example.com"), links.get(0).getUrl());
  }

  @Test
  void setServerLinksDoesNotWriteWhenRejected() {
    when(connection.getState()).thenReturn(StateRegistry.HANDSHAKE);

    assertThrows(IllegalStateException.class, () -> player.setServerLinks(List.of(WEBSITE)));
    verify(connection, never()).write(any());
  }
}
