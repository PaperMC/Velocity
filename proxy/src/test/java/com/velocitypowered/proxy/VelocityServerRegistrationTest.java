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

package com.velocitypowered.proxy;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.velocitypowered.proxy.config.VelocityConfiguration;
import com.velocitypowered.proxy.connection.client.ConnectedPlayer;
import java.lang.reflect.Field;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class VelocityServerRegistrationTest {

  private static final UUID PLAYER_UUID =
      UUID.fromString("87f7f2a2-8b0a-4f3d-9d1a-3b1d0e9a1e21");

  private VelocityServer server;
  private VelocityConfiguration configuration;

  private static ConnectedPlayer mockConnection(String name, UUID uuid) {
    ConnectedPlayer connection = Mockito.mock(ConnectedPlayer.class);
    when(connection.getUsername()).thenReturn(name);
    when(connection.getUniqueId()).thenReturn(uuid);

    // ConnectedPlayer stores the flag in a field, so the mock has to carry one too.
    AtomicBoolean registered = new AtomicBoolean(false);
    doAnswer(invocation -> {
      registered.set(invocation.getArgument(0));
      return null;
    }).when(connection).setRegisteredWithProxy(anyBoolean());
    when(connection.isRegisteredWithProxy()).thenAnswer(invocation -> registered.get());

    return connection;
  }

  @BeforeEach
  void setUp() throws ReflectiveOperationException {
    this.server = new VelocityServer(new ProxyOptions(new String[0]));
    this.configuration = mock(VelocityConfiguration.class);
    when(this.configuration.isOnlineModeKickExistingPlayers()).thenReturn(false);

    Field field = VelocityServer.class.getDeclaredField("configuration");
    field.setAccessible(true);
    field.set(this.server, this.configuration);
  }

  @Test
  void rejectedConnectionDoesNotRunDisconnectCleanup() {
    ConnectedPlayer first = mockConnection("Player", PLAYER_UUID);
    ConnectedPlayer duplicate = mockConnection("Player", PLAYER_UUID);

    assertTrue(this.server.registerConnection(first));
    assertFalse(this.server.registerConnection(duplicate));

    this.server.unregisterConnection(duplicate);
    verify(duplicate, never()).disconnected();
    assertSame(first, this.server.getPlayer(PLAYER_UUID).orElseThrow(),
        "a rejected login must not evict the connection that owns the registration");
    assertSame(first, this.server.getPlayer("Player").orElseThrow(),
        "a rejected login must not evict the connection that owns the registration");

    // The player that owns the registration keeps its cleanup.
    this.server.unregisterConnection(first);
    verify(first, times(1)).disconnected();
    assertFalse(this.server.getPlayer(PLAYER_UUID).isPresent());
  }

  @Test
  void registeredConnectionRunsDisconnectCleanupOnce() {
    ConnectedPlayer connection = mockConnection("Player", PLAYER_UUID);

    assertTrue(this.server.registerConnection(connection));
    assertTrue(this.server.getPlayer(PLAYER_UUID).isPresent());

    this.server.unregisterConnection(connection);
    this.server.unregisterConnection(connection);

    verify(connection, times(1)).disconnected();
    assertFalse(this.server.getPlayer(PLAYER_UUID).isPresent());
  }

  @Test
  void replacedConnectionStillRunsDisconnectCleanup() {
    when(this.configuration.isOnlineModeKickExistingPlayers()).thenReturn(true);

    ConnectedPlayer oldConnection = mockConnection("Player", PLAYER_UUID);
    ConnectedPlayer newConnection = mockConnection("Player", PLAYER_UUID);

    assertTrue(this.server.registerConnection(oldConnection));
    assertTrue(this.server.registerConnection(newConnection));

    // The new connection claimed both registry slots, so the old one can no longer be found by
    // identity - it still has to be cleaned up or its boss bars would keep a reference to it.
    this.server.unregisterConnection(oldConnection);

    verify(oldConnection, times(1)).disconnected();
    assertSame(newConnection, this.server.getPlayer(PLAYER_UUID).orElseThrow(),
        "the replacement keeps its registry slots");

    // The replacement is untouched by the cleanup of the connection it replaced.
    this.server.unregisterConnection(newConnection);
    verify(newConnection, times(1)).disconnected();
    assertFalse(this.server.getPlayer(PLAYER_UUID).isPresent());
  }
}
