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

package com.velocitypowered.proxy.connection.backend;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.api.util.ServerLink;
import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.connection.MinecraftConnection;
import com.velocitypowered.proxy.connection.client.ClientPlaySessionHandler;
import com.velocitypowered.proxy.connection.client.ConnectedPlayer;
import com.velocitypowered.proxy.protocol.packet.chat.ComponentHolder;
import com.velocitypowered.proxy.protocol.packet.config.ClientboundServerLinksPacket;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

class ServerLinksTrackingTest {

  private static ClientboundServerLinksPacket packet() {
    return new ClientboundServerLinksPacket(List.of(
        new ClientboundServerLinksPacket.ServerLink(
            ServerLink.Type.WEBSITE.ordinal(), null, "https://example.com"),
        new ClientboundServerLinksPacket.ServerLink(-1,
            new ComponentHolder(ProtocolVersion.MINECRAFT_1_21, Component.text("Discord")),
            "https://discord.example.com")));
  }

  @Test
  void configurationServerLinksAreTrackedBeforeForwarding() {
    final VelocityServer server = mock(VelocityServer.class);
    final VelocityServerConnection serverConn = mock(VelocityServerConnection.class);
    final ConnectedPlayer player = mock(ConnectedPlayer.class);
    final MinecraftConnection connection = mock(MinecraftConnection.class);
    when(serverConn.getPlayer()).thenReturn(player);
    when(player.getConnection()).thenReturn(connection);

    final ConfigSessionHandler handler =
        new ConfigSessionHandler(server, serverConn, new CompletableFuture<>());
    final ClientboundServerLinksPacket packet = packet();

    assertTrue(handler.handle(packet));

    final InOrder order = inOrder(player, connection);
    order.verify(player).setServerLinksFromBackend(packet);
    order.verify(connection).write(packet);
  }

  @Test
  void playServerLinksAreTrackedBeforeForwarding() {
    final VelocityServer server = mock(VelocityServer.class);
    final VelocityServerConnection serverConn = mock(VelocityServerConnection.class);
    final ConnectedPlayer player = mock(ConnectedPlayer.class);
    final MinecraftConnection playerConnection = mock(MinecraftConnection.class);
    when(serverConn.getPlayer()).thenReturn(player);
    when(player.getConnection()).thenReturn(playerConnection);
    when(playerConnection.getActiveSessionHandler())
        .thenReturn(mock(ClientPlaySessionHandler.class));

    final BackendPlaySessionHandler handler = new BackendPlaySessionHandler(server, serverConn);
    final ClientboundServerLinksPacket packet = packet();

    handler.handleGeneric(packet);

    final InOrder order = inOrder(player, playerConnection);
    order.verify(player).setServerLinksFromBackend(packet);
    order.verify(playerConnection).delayedWrite(packet);
  }
}
