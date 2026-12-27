package com.hwans.screenshareserver.service.sharing;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hwans.screenshareserver.common.security.jwt.JwtTokenProvider;
import com.hwans.screenshareserver.dto.sharing.ChannelUserDto;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class SharingWebSocketHandlerTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final AtomicInteger SESSION_SEQUENCE = new AtomicInteger();

    private final UUID channelId = UUID.randomUUID();
    private final UUID hostId = UUID.randomUUID();
    private final UUID guestId = UUID.randomUUID();
    private JwtTokenProvider jwtTokenProvider;
    private SharingWebSocketHandler handler;

    /** A connected browser tab: records what it receives. */
    private class Tab {
        final WebSocketSession session = mock(WebSocketSession.class);
        final List<String> received = new ArrayList<>();
        final String token;
        CloseStatus closedWith;

        Tab(UUID userId, boolean host) throws IOException {
            token = host ? jwtTokenProvider.createHostToken(userId, channelId) : jwtTokenProvider.createGuestToken(userId, channelId);
            when(session.getId()).thenReturn("session-" + SESSION_SEQUENCE.incrementAndGet());
            when(session.isOpen()).thenAnswer(call -> closedWith == null);
            doAnswer(call -> {
                JsonNode message = MAPPER.readTree(((WebSocketMessage<?>) call.getArgument(0)).getPayload().toString());
                received.add(message.get("type").asText()
                        + (message.path("user").has("id") ? ":" + nameOf(message.path("user").path("id").asText()) : "")
                        + (message.has("reason") ? ":" + message.get("reason").asText() : ""));
                return null;
            }).when(session).sendMessage(any());
            doAnswer(call -> {
                closedWith = call.getArgument(0);
                return null;
            }).when(session).close(any());
        }

        Tab send(String type, String fields) throws IOException {
            handler.handleTextMessage(session, new TextMessage("{\"type\":\"" + type + "\",\"authorizationToken\":\"" + token + "\"" + fields + "}"));
            return this;
        }

        Tab join() throws IOException {
            return send("JOIN_CHANNEL", "");
        }

        void lose() {
            closedWith = closedWith == null ? CloseStatus.NO_CLOSE_FRAME : closedWith;
            handler.afterConnectionClosed(session, closedWith);
        }

        List<String> take() {
            var messages = List.copyOf(received);
            received.clear();
            return messages;
        }
    }

    private String nameOf(String id) {
        return id.equals(hostId.toString()) ? "host" : id.equals(guestId.toString()) ? "guest" : "other";
    }

    private Set<UUID> userIds() {
        return handler.getChannelUsers(channelId).getData().stream().map(ChannelUserDto::getId).collect(Collectors.toSet());
    }

    @BeforeEach
    void setUp() {
        jwtTokenProvider = new JwtTokenProvider("dGVzdC1vbmx5LXNlY3JldC10ZXN0LW9ubHktc2VjcmV0LXRlc3Qtb25seQ==");
        jwtTokenProvider.afterPropertiesSet();
        handler = new SharingWebSocketHandler(jwtTokenProvider);
    }

    @Test
    void joiningIsAnnouncedAndConfirmed() throws IOException {
        var host = new Tab(hostId, true).join();
        var guest = new Tab(guestId, false).join();

        assertEquals(List.of("CHANNEL_JOINED:host", "JOIN_USER:guest"), host.take());
        assertEquals(List.of("CHANNEL_JOINED:guest"), guest.take());
        assertEquals(Set.of(hostId, guestId), userIds());
    }

    @Test
    void aReloadedPageTakesOverItsSeat() throws IOException {
        var host = new Tab(hostId, true).join();
        var before = new Tab(guestId, false).join();
        host.take();

        // The new page connects before the close of the old one has been noticed.
        var after = new Tab(guestId, false).join();
        assertEquals(CloseStatus.SESSION_NOT_RELIABLE, before.closedWith);
        before.lose();

        assertEquals(List.of("CHANNEL_JOINED:guest"), after.take(), "the new page has to be told that it is in");
        assertEquals(List.of("PART_USER:guest", "JOIN_USER:guest"), host.take(), "the host has to set up a new connection");
        assertEquals(Set.of(hostId, guestId), userIds(), "the late close must not remove the new session");

        after.lose();
        assertEquals(List.of("PART_USER:guest"), host.take());
        assertEquals(Set.of(hostId), userIds());
    }

    @Test
    void comingBackAfterALostConnectionJoinsAgain() throws IOException {
        var host = new Tab(hostId, true).join();
        new Tab(guestId, false).join().lose();
        var back = new Tab(guestId, false).join();

        assertEquals(List.of("CHANNEL_JOINED:host", "JOIN_USER:guest", "PART_USER:guest", "JOIN_USER:guest"), host.take());
        assertEquals(List.of("CHANNEL_JOINED:guest"), back.take());
    }

    @Test
    void leavingOnPurposeIsToldApartFromALostConnection() throws IOException {
        var host = new Tab(hostId, true).join();
        var guest = new Tab(guestId, false).join();
        guest.take();

        host.send("PART_CHANNEL", "");
        host.lose();

        assertEquals(List.of("PART_USER:host:LEFT"), guest.take());
        assertEquals(Set.of(guestId), userIds());
    }

    @Test
    void anEmptyChannelIsForgotten() throws IOException {
        var host = new Tab(hostId, true).join();
        assertEquals(Set.of(channelId), handler.getActiveChannelIds());
        host.lose();
        assertTrue(handler.getActiveChannelIds().isEmpty());
        assertEquals(0, handler.getChannelUserCount(channelId));
        assertTrue(userIds().isEmpty());
    }

    @Test
    void aBrokenConnectionDoesNotStopTheOthers() throws IOException {
        var otherId = UUID.randomUUID();
        var host = new Tab(hostId, true).join();
        var broken = new Tab(guestId, false).join();
        var other = new Tab(otherId, false).join();
        host.take();
        other.take();
        doThrow(new IllegalStateException("closed")).when(broken.session).sendMessage(any());

        host.send("REACTION", ",\"emoji\":\"x\"");
        handler.broadcastUserUpdated(channelId, ChannelUserDto.builder().id(hostId).build());

        assertEquals(List.of("REACTION", "USER_UPDATED:host"), other.take());
    }

    @Test
    void theHostCanRemoveAGuestWhoThenHasNoSay() throws IOException {
        var host = new Tab(hostId, true).join();
        var guest = new Tab(guestId, false).join();
        guest.take();
        host.take();

        host.send("KICK", ",\"userId\":\"" + guestId + "\"");
        assertEquals(List.of("KICKED"), guest.take());
        assertEquals(CloseStatus.NORMAL, guest.closedWith);
        guest.lose();
        assertEquals(List.of("PART_USER:guest"), host.take());

        guest.send("REACTION", ",\"emoji\":\"x\"");
        assertTrue(host.take().isEmpty());
    }

    @Test
    void aGuestCannotRemoveOthersOrDraw() throws IOException {
        var host = new Tab(hostId, true).join();
        var guest = new Tab(guestId, false).join();
        host.take();

        guest.send("KICK", ",\"userId\":\"" + hostId + "\"");
        guest.send("DRAW", ",\"points\":[0.1,0.2]");
        guest.send("CLEAR_DRAW", "");

        assertTrue(host.take().isEmpty());
        assertNull(host.closedWith);
    }

    @Test
    void aRemovedGuestCannotComeBackWithTheSameToken() throws IOException {
        var host = new Tab(hostId, true).join();
        new Tab(guestId, false).join();
        host.send("KICK", ",\"userId\":\"" + guestId + "\"");
        assertTrue(handler.isRemoved(guestId));
        host.take();

        var again = new Tab(guestId, false).join();
        assertEquals(List.of("KICKED"), again.take());
        assertEquals(CloseStatus.NORMAL, again.closedWith);
        assertTrue(host.take().isEmpty());

        handler.forgetChannel(UUID.randomUUID());
        assertTrue(handler.isRemoved(guestId));
        handler.forgetChannel(channelId);
        assertFalse(handler.isRemoved(guestId));
    }

    @Test
    void oneConnectionHoldsOneSeat() throws IOException {
        var guest = new Tab(guestId, false).join();
        var other = jwtTokenProvider.createGuestToken(UUID.randomUUID(), channelId);
        handler.handleTextMessage(guest.session, new TextMessage("{\"type\":\"JOIN_CHANNEL\",\"authorizationToken\":\"" + other + "\"}"));
        assertEquals(Set.of(guestId), userIds());

        guest.lose();
        assertTrue(userIds().isEmpty());
    }

    @Test
    void anInvalidTokenIsToldApartFromAnError() throws IOException {
        for (var token : new String[]{"\"x.y.z\"", "\"\"", "null"}) {
            var tab = new Tab(guestId, false);
            handler.handleTextMessage(tab.session, new TextMessage("{\"type\":\"JOIN_CHANNEL\",\"authorizationToken\":" + token + "}"));
            assertEquals(SharingWebSocketHandler.INVALID_TOKEN, tab.closedWith);
        }
    }
}
