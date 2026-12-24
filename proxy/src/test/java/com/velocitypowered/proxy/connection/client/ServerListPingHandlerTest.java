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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.api.proxy.server.ServerPing;
import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.config.PingPassthroughMode;
import com.velocitypowered.proxy.config.VelocityConfiguration;
import com.velocitypowered.proxy.connection.MinecraftConnection;
import com.velocitypowered.proxy.connection.util.ServerListPingHandler;
import com.velocitypowered.proxy.connection.util.VelocityInboundConnection;
import com.velocitypowered.proxy.event.VelocityEventManager;
import com.velocitypowered.proxy.protocol.packet.StatusRequestPacket;
import com.velocitypowered.proxy.protocol.packet.StatusResponsePacket;
import com.velocitypowered.proxy.server.VelocityRegisteredServer;
import io.netty.channel.EventLoop;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * Runs a client status request through the real and
 * {@link ServerListPingHandler}, with a backend that only provides its raw status JSON, and
 * checks the {@code contact} field in the JSON written back to the client.
 */
class ServerListPingHandlerTest {

    private static final ProtocolVersion VERSION = ProtocolVersion.MAXIMUM_VERSION;

    // Passthrough modes. The last argument is the new "contact" flag of PingPassthroughMode:
    // adapt these two lines if your implementation names or orders it differently.
    private static final PingPassthroughMode PASS_CONTACT =
            new PingPassthroughMode(false, false, false, false, false, true);
    private static final PingPassthroughMode PASS_DESCRIPTION_ONLY =
            new PingPassthroughMode(false, false, true, false, false, false);

    private VelocityServer server;
    private VelocityConfiguration config;
    private MinecraftConnection clientConnection;
    private VelocityInboundConnection inbound;
    private VelocityRegisteredServer backend;

    @BeforeEach
    void setUp() {
        server = mock(VelocityServer.class);
        config = mock(VelocityConfiguration.class);
        when(server.getConfiguration()).thenReturn(config);
        when(server.getServerListPingHandler()).thenReturn(new ServerListPingHandler(server));

        // ProxyPingEvent: no plugin, the event comes back unchanged (result allowed by default).
        VelocityEventManager eventManager = mock(VelocityEventManager.class);
        when(server.getEventManager()).thenReturn(eventManager);
        when(eventManager.fire(any()))
                .thenAnswer(inv -> CompletableFuture.completedFuture(inv.getArgument(0)));

        // Local ping built from the config (used as the fallback and for non-passed fields).
        when(config.getMotd()).thenReturn(Component.text("proxy"));
        when(config.getShowMaxPlayers()).thenReturn(500);
        when(config.getFavicon()).thenReturn(Optional.empty());
        when(config.getContact()).thenReturn(""); // adapt to your config getter
        when(config.getAttemptConnectionOrder()).thenReturn(List.of("lobby"));
        when(config.getForcedHosts()).thenReturn(Map.of());

        // Client side: run "async" callbacks immediately on the calling thread.
        EventLoop eventLoop = mock(EventLoop.class);
        doAnswer(inv -> {
            inv.<Runnable>getArgument(0).run();
            return null;
        }).when(eventLoop).execute(any());
        clientConnection = mock(MinecraftConnection.class);
        when(clientConnection.eventLoop()).thenReturn(eventLoop);
        when(clientConnection.getProtocolVersion()).thenReturn(VERSION);

        inbound = mock(VelocityInboundConnection.class);
        when(inbound.getConnection()).thenReturn(clientConnection);
        when(inbound.getProtocolVersion()).thenReturn(VERSION);
        when(inbound.getVirtualHost()).thenReturn(Optional.empty());

        backend = mock(VelocityRegisteredServer.class);
        when(server.getServer("lobby")).thenReturn(Optional.of(backend));
    }

    @Test
    void backendContactReachesClient() {
        JsonObject response = pingThroughProxy(
                backendJson(",\"contact\":\"owner@example.com\""), PASS_CONTACT);

        assertEquals("owner@example.com", response.get("contact").getAsString());
    }

    @Test
    void configContactIsUsedWhenContactIsNotPassedThrough() {
        when(config.getContact()).thenReturn("proxy@example.com");

        JsonObject response = pingThroughProxy(
                backendJson(",\"contact\":\"owner@example.com\""), PASS_DESCRIPTION_ONLY);

        assertEquals("proxy@example.com", response.get("contact").getAsString());
    }

    @Test
    void noContactFieldWhenBackendSendsNone() {
        JsonObject response = pingThroughProxy(backendJson(""), PASS_CONTACT);

        assertFalse(response.has("contact"));
    }

    /**
     * Sends a status request from the client and returns the JSON the proxy writes back.
     *
     * @param backendJson the raw status JSON the backend answers with
     * @param mode the ping passthrough configuration
     */
    private JsonObject pingThroughProxy(String backendJson, PingPassthroughMode mode) {
        when(config.getPingPassthrough()).thenReturn(mode);
        // The backend's raw JSON, decoded exactly like PingSessionHandler does
        // (its constructor is package-private, so it can't be used from this package).
        when(backend.ping(any(), any())).thenAnswer(inv -> CompletableFuture.completedFuture(
                VelocityServer.getPingGsonInstance(VERSION).fromJson(backendJson, ServerPing.class)));

        new StatusSessionHandler(server, inbound).handle(StatusRequestPacket.INSTANCE);

        ArgumentCaptor<Object> written = ArgumentCaptor.forClass(Object.class);
        verify(clientConnection).write(written.capture());
        StatusResponsePacket packet =
                assertInstanceOf(StatusResponsePacket.class, written.getValue());
        return JsonParser.parseString(packet.getStatus()).getAsJsonObject();
    }

    private static String backendJson(String extraFields) {
        return "{\"version\":{\"name\":\"26.4\",\"protocol\":" + VERSION.getProtocol() + "},"
                + "\"description\":{\"text\":\"backend\"}" + extraFields + "}";
    }
}
