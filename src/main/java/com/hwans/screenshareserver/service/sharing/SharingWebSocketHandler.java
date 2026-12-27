package com.hwans.screenshareserver.service.sharing;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.hwans.screenshareserver.common.security.RoleType;
import com.hwans.screenshareserver.dto.common.CollectionDto;
import com.hwans.screenshareserver.service.authentication.UserAuthenticationDetails;
import com.hwans.screenshareserver.common.security.jwt.JwtTokenProvider;
import com.hwans.screenshareserver.dto.sharing.*;
import io.jsonwebtoken.JwtException;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

@Slf4j
@Component
@RequiredArgsConstructor
public class SharingWebSocketHandler extends TextWebSocketHandler {

    // A viewer on a slow network may lag this far behind before the connection is given up.
    private static final int SEND_TIME_LIMIT_MS = 10_000;
    private static final int SEND_BUFFER_LIMIT_BYTES = 1024 * 1024;

    /**
     * The token is no longer valid, so that connecting again with it is pointless.
     */
    static final CloseStatus INVALID_TOKEN = new CloseStatus(4401, "invalid token");

    // ObjectMapper is thread-safe and expensive to create.
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    @Getter
    private static class SharingSession {
        private final WebSocketSession session;
        private final UUID userId;
        private final UUID channelId;
        private final RoleType roleType;

        SharingSession(WebSocketSession session, UUID userId, UUID channelId, RoleType roleType) {
            // Several users' threads write to the same session; a plain session does not allow that.
            this.session = new ConcurrentWebSocketSessionDecorator(session, SEND_TIME_LIMIT_MS, SEND_BUFFER_LIMIT_BYTES);
            this.userId = userId;
            this.channelId = channelId;
            this.roleType = roleType;
        }

        public boolean sendMessage(PayloadDto payloadDto) {
            try {
                this.session.sendMessage(new TextMessage(OBJECT_MAPPER.writeValueAsString(payloadDto)));
                return true;
            } catch (IOException | RuntimeException e) {
                // One broken connection must not keep the others from getting the message.
                log.debug("Could not send {} to {}: {}", payloadDto.getType(), userId, e.toString());
                return false;
            }
        }

        public void close(CloseStatus status) {
            try {
                this.session.close(status);
            } catch (IOException | RuntimeException e) {
                log.debug("Could not close the session of {}: {}", userId, e.toString());
            }
        }

        public ChannelUserDto toChannelUserDto() {
            return ChannelUserDto.builder()
                    .id(this.userId)
                    .roleType(this.roleType)
                    .build();
        }
    }

    private final JwtTokenProvider jwtTokenProvider;
    // The three maps change together, guarded by membershipLock; reading needs no lock.
    private final Object membershipLock = new Object();
    // WebSocket session id -> user id, only for the session that currently holds the user's seat.
    private final Map<String, UUID> sessions = new ConcurrentHashMap<>();
    private final Map<UUID, SharingSession> userSessions = new ConcurrentHashMap<>();
    private final Map<UUID, Set<UUID>> channels = new ConcurrentHashMap<>();
    // User id -> channel id of those the host removed; their tokens have not expired yet.
    private final Map<UUID, UUID> removedUsers = new ConcurrentHashMap<>();

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        var partedSession = removeFromChannel(session.getId());
        if (partedSession != null) {
            announcePart(partedSession, null);
        }
    }

    @Override
    public void handleTextMessage(WebSocketSession session, TextMessage message) throws IOException {
        var payload = OBJECT_MAPPER.readValue(message.getPayload(), PayloadDto.class);
        UserAuthenticationDetails userAuthenticationDetails;
        try {
            userAuthenticationDetails = jwtTokenProvider.getUserAuthenticationDetails(payload.getAuthorizationToken());
        } catch (JwtException | IllegalArgumentException e) {
            session.close(INVALID_TOKEN);
            return;
        }

        // Everything but joining is reserved for the session that holds the seat: a user who was
        // removed or replaced still has a valid token.
        if (payload.getType() != PayloadType.JOIN_CHANNEL
                && !userAuthenticationDetails.getId().equals(sessions.get(session.getId()))) {
            return;
        }

        switch (payload.getType()) {
            case JOIN_CHANNEL -> {
                OnJoinChannel(session, userAuthenticationDetails);
            }
            case PART_CHANNEL -> {
                OnPartChannel(session);
            }
            case RELAY_SESSION_DESCRIPTION -> {
                OnRelaySessionDescription(userAuthenticationDetails, (RelaySessionDescriptionPayloadDto) payload);
            }
            case RELAY_ICE_CANDIDATE -> {
                OnRelayIceCandidate(userAuthenticationDetails, (RelayIceCandidatePayloadDto) payload);
            }
            case REACTION -> {
                OnReaction(userAuthenticationDetails, (ReactionPayloadDto) payload);
            }
            case KICK -> {
                OnKick(userAuthenticationDetails, (KickPayloadDto) payload);
            }
            case DRAW -> {
                OnDraw(userAuthenticationDetails, (DrawPayloadDto) payload);
            }
            case CLEAR_DRAW -> {
                OnClearDraw(userAuthenticationDetails);
            }
        }
    }

    private void OnJoinChannel(WebSocketSession session, UserAuthenticationDetails userAuthenticationDetails) {
        var userId = userAuthenticationDetails.getId();
        var channelId = userAuthenticationDetails.getChannelId();
        var roleType = userAuthenticationDetails.getAuthorities().stream().map(x -> RoleType.fromName(x.getAuthority())).findFirst().orElse(RoleType.UNKNOWN);

        var joinedSession = new SharingSession(session, userId, channelId, roleType);
        SharingSession replacedSession = null;
        boolean isRejoin = false;
        synchronized (membershipLock) {
            var seatedUserId = sessions.get(session.getId());
            if (seatedUserId != null && !seatedUserId.equals(userId)) {
                // One connection, one seat: the first one would never be given up otherwise.
                return;
            }
            if (removedUsers.containsKey(userId)) {
                sendKickedAndClose(joinedSession);
                return;
            }
            var existingSession = userSessions.get(userId);
            if (existingSession != null && existingSession.getSession().getId().equals(session.getId())) {
                joinedSession = existingSession;
            } else {
                userSessions.put(userId, joinedSession);
                sessions.put(session.getId(), userId);
                isRejoin = !channels.computeIfAbsent(channelId, id -> ConcurrentHashMap.newKeySet()).add(userId);
                if (existingSession != null) {
                    // From here on the close of the old session no longer concerns this user.
                    sessions.remove(existingSession.getSession().getId());
                    replacedSession = existingSession;
                }
            }
        }

        if (replacedSession != null) {
            replacedSession.close(CloseStatus.SESSION_NOT_RELIABLE);
        }

        var joinedUser = joinedSession.toChannelUserDto();
        // Confirmed first: the host answers the announcement below with an offer.
        joinedSession.sendMessage(ChannelUserPayloadDto.builder().type(PayloadType.CHANNEL_JOINED).user(joinedUser).build());
        if (isRejoin) {
            // A reloaded page has lost its peer connections, so the others have to start over with it.
            broadcastToChannel(channelId, ChannelUserPayloadDto.builder().type(PayloadType.PART_USER).user(joinedUser).build(), userId);
        }
        broadcastToChannel(channelId, ChannelUserPayloadDto.builder().type(PayloadType.JOIN_USER).user(joinedUser).build(), userId);
    }

    private void OnPartChannel(WebSocketSession session) {
        var partedSession = removeFromChannel(session.getId());
        if (partedSession != null) {
            announcePart(partedSession, ChannelUserPayloadDto.REASON_LEFT);
            partedSession.sendMessage(ChannelUserPayloadDto.builder().type(PayloadType.CHANNEL_PARTED).user(partedSession.toChannelUserDto()).build());
        }
    }

    /**
     * Gives up the seat held by the given WebSocket session. Returns null if it holds none, for
     * example because the same user has joined again from another session in the meantime.
     */
    private SharingSession removeFromChannel(String sessionId) {
        synchronized (membershipLock) {
            var userId = sessions.remove(sessionId);
            if (userId == null) {
                return null;
            }
            var sharingSession = userSessions.remove(userId);
            if (sharingSession == null) {
                return null;
            }
            channels.computeIfPresent(sharingSession.getChannelId(), (id, channelUsers) -> {
                channelUsers.remove(userId);
                return channelUsers.isEmpty() ? null : channelUsers;
            });
            return sharingSession;
        }
    }

    private void announcePart(SharingSession partedSession, String reason) {
        broadcastToChannel(partedSession.getChannelId(), ChannelUserPayloadDto.builder()
                .type(PayloadType.PART_USER)
                .user(partedSession.toChannelUserDto())
                .reason(reason)
                .build(), partedSession.getUserId());
    }

    private void OnRelaySessionDescription(UserAuthenticationDetails userAuthenticationDetails, RelaySessionDescriptionPayloadDto relaySessionDescriptionPayloadDto) {
        sendToChannelUser(userAuthenticationDetails.getChannelId(), relaySessionDescriptionPayloadDto.getUserId(), RelaySessionDescriptionPayloadDto
                .builder()
                .type(PayloadType.RELAY_SESSION_DESCRIPTION)
                .userId(userAuthenticationDetails.getId())
                .sessionDescription(relaySessionDescriptionPayloadDto.getSessionDescription())
                .build());
    }

    private void OnRelayIceCandidate(UserAuthenticationDetails userAuthenticationDetails, RelayIceCandidatePayloadDto relayIceCandidatePayloadDto) {
        sendToChannelUser(userAuthenticationDetails.getChannelId(), relayIceCandidatePayloadDto.getUserId(), RelayIceCandidatePayloadDto
                .builder()
                .type(PayloadType.RELAY_ICE_CANDIDATE)
                .userId(userAuthenticationDetails.getId())
                .iceCandidate(relayIceCandidatePayloadDto.getIceCandidate())
                .build());
    }

    private void OnReaction(UserAuthenticationDetails userAuthenticationDetails, ReactionPayloadDto reactionPayloadDto) {
        var channelId = userAuthenticationDetails.getChannelId();
        var emoji = reactionPayloadDto.getEmoji();
        if (emoji == null || emoji.isBlank() || emoji.length() > 16) {
            return;
        }
        var payload = ReactionPayloadDto.builder()
                .type(PayloadType.REACTION)
                .emoji(emoji)
                .userId(userAuthenticationDetails.getId())
                .build();
        // Broadcast to everyone except the sender (the sender animates locally).
        broadcastToChannel(channelId, payload, userAuthenticationDetails.getId());
    }

    private void OnKick(UserAuthenticationDetails userAuthenticationDetails, KickPayloadDto kickPayloadDto) {
        if (!userAuthenticationDetails.isHost()) {
            return;
        }
        var channelId = userAuthenticationDetails.getChannelId();
        var targetUserId = kickPayloadDto.getUserId();
        if (targetUserId == null || targetUserId.equals(userAuthenticationDetails.getId())) {
            return;
        }
        var targetSession = findInChannel(channelId, targetUserId);
        if (targetSession == null) {
            return;
        }
        removedUsers.put(targetUserId, channelId);
        // afterConnectionClosed takes care of removing them and broadcasting PART_USER to the rest.
        sendKickedAndClose(targetSession);
    }

    private void sendKickedAndClose(SharingSession sharingSession) {
        sharingSession.sendMessage(KickPayloadDto.builder().type(PayloadType.KICKED).userId(sharingSession.getUserId()).build());
        sharingSession.close(CloseStatus.NORMAL);
    }

    /**
     * Whether the host has removed this user from the channel.
     */
    public boolean isRemoved(UUID userId) {
        return removedUsers.containsKey(userId);
    }

    /**
     * Drops what is remembered about a channel that has been deleted.
     */
    public void forgetChannel(UUID channelId) {
        removedUsers.values().removeIf(channelId::equals);
    }

    private void OnDraw(UserAuthenticationDetails userAuthenticationDetails, DrawPayloadDto drawPayloadDto) {
        // Only the host may draw annotations over the shared screen.
        if (!userAuthenticationDetails.isHost()) {
            return;
        }
        var points = drawPayloadDto.getPoints();
        // Reject empty / oversized batches (each point is an [x, y] pair).
        if (points == null || points.isEmpty() || points.size() % 2 != 0 || points.size() > 2000) {
            return;
        }
        var channelId = userAuthenticationDetails.getChannelId();
        var payload = DrawPayloadDto.builder()
                .type(PayloadType.DRAW)
                .strokeId(drawPayloadDto.getStrokeId())
                .mode(drawPayloadDto.getMode())
                .color(drawPayloadDto.getColor())
                .width(drawPayloadDto.getWidth())
                .points(points)
                .userId(userAuthenticationDetails.getId())
                .build();

        var targetUserId = drawPayloadDto.getTargetUserId();
        if (targetUserId != null) {
            // Directed delivery: replay existing strokes to a single new joiner
            // without re-drawing them for everyone already in the channel.
            sendToChannelUser(channelId, targetUserId, payload);
            return;
        }

        // The host renders locally; broadcast to everyone else.
        broadcastToChannel(channelId, payload, userAuthenticationDetails.getId());
    }

    private void OnClearDraw(UserAuthenticationDetails userAuthenticationDetails) {
        if (!userAuthenticationDetails.isHost()) {
            return;
        }
        var channelId = userAuthenticationDetails.getChannelId();
        var payload = DrawPayloadDto.builder()
                .type(PayloadType.CLEAR_DRAW)
                .userId(userAuthenticationDetails.getId())
                .build();
        broadcastToChannel(channelId, payload, userAuthenticationDetails.getId());
    }

    private SharingSession findInChannel(UUID channelId, UUID userId) {
        var sharingSession = userId == null ? null : userSessions.get(userId);
        return sharingSession != null && sharingSession.getChannelId().equals(channelId) ? sharingSession : null;
    }

    private void sendToChannelUser(UUID channelId, UUID userId, PayloadDto payload) {
        var sharingSession = findInChannel(channelId, userId);
        if (sharingSession != null) {
            sharingSession.sendMessage(payload);
        }
    }

    private void broadcastToChannel(UUID channelId, PayloadDto payload, UUID excludeUserId) {
        var channelUsers = channels.get(channelId);
        if (channelUsers == null) {
            return;
        }
        channelUsers.stream()
                .map(userSessions::get)
                .filter(Objects::nonNull)
                .filter(s -> excludeUserId == null || !s.getUserId().equals(excludeUserId))
                .forEach(s -> s.sendMessage(payload));
    }

    public void broadcastNewMessage(UUID channelId, SimpleMessageDto simpleMessageDto) {
        broadcastToChannel(channelId, NewMessagePayloadDto.builder().type(PayloadType.NEW_MESSAGE).message(simpleMessageDto).build(), null);
    }

    public void broadcastUserUpdated(UUID channelId, ChannelUserDto updatedUser) {
        broadcastToChannel(channelId, ChannelUserPayloadDto.builder().type(PayloadType.USER_UPDATED).user(updatedUser).build(), null);
    }

    public CollectionDto<ChannelUserDto> getChannelUsers(UUID channelId) {
        var channelUsers = channels.get(channelId);
        if (channelUsers == null) {
            return CollectionDto.<ChannelUserDto>builder()
                    .data(Collections.emptyList())
                    .size(0)
                    .build();
        }

        var channelUserDtoList = channelUsers.stream()
                .map(userSessions::get)
                .filter(Objects::nonNull)
                .map(SharingSession::toChannelUserDto)
                .toList();

        return CollectionDto.<ChannelUserDto>builder()
                .data(channelUserDtoList)
                .size(channelUserDtoList.size())
                .build();
    }

    /**
     * Channel ids that currently have at least one connected user.
     */
    public Set<UUID> getActiveChannelIds() {
        return channels.entrySet().stream()
                .filter(entry -> entry.getValue() != null && !entry.getValue().isEmpty())
                .map(Map.Entry::getKey)
                .collect(Collectors.toSet());
    }

    /**
     * Channel ids that currently have a connected host (used for the public list).
     */
    public Set<UUID> getActiveChannelIdsWithHost() {
        return channels.entrySet().stream()
                .filter(entry -> entry.getValue() != null && entry.getValue().stream().anyMatch(userId -> {
                    var sharingSession = userSessions.get(userId);
                    return sharingSession != null && sharingSession.getRoleType() == RoleType.HOST;
                }))
                .map(Map.Entry::getKey)
                .collect(Collectors.toSet());
    }

    public int getChannelUserCount(UUID channelId) {
        var channelUsers = channels.get(channelId);
        return channelUsers == null ? 0 : channelUsers.size();
    }

    public Set<UUID> getChannelUserIds(UUID channelId) {
        var channelUsers = channels.get(channelId);
        return channelUsers == null ? Collections.emptySet() : new HashSet<>(channelUsers);
    }
}
