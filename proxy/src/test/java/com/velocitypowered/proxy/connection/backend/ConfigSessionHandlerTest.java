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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.velocitypowered.api.proxy.server.ServerInfo;
import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.connection.client.ConnectedPlayer;
import com.velocitypowered.proxy.connection.util.ConnectionRequestResults;
import com.velocitypowered.proxy.server.VelocityRegisteredServer;
import java.net.InetSocketAddress;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

class ConfigSessionHandlerTest {

  @Test
  void removesPlayerOnDisconnectDuringReconfiguration() {
    VelocityServer proxy = mock(VelocityServer.class);
    ConnectedPlayer player = mock(ConnectedPlayer.class);
    when(player.getUniqueId()).thenReturn(UUID.randomUUID());
    VelocityRegisteredServer backend = new VelocityRegisteredServer(proxy,
        new ServerInfo("lobby", new InetSocketAddress("127.0.0.1", 25565)));
    VelocityServerConnection connection =
        new VelocityServerConnection(backend, null, player, proxy);
    connection.completeJoin();
    backend.addPlayer(player);

    ConfigSessionHandler handler = new ConfigSessionHandler(proxy, connection,
        CompletableFuture.completedFuture(ConnectionRequestResults.successful(backend)));
    handler.disconnected();

    assertTrue(backend.getPlayersConnected().isEmpty());
  }
}
