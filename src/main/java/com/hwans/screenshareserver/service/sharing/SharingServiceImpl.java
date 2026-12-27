package com.hwans.screenshareserver.service.sharing;

import com.hwans.screenshareserver.common.Constants;
import com.hwans.screenshareserver.common.errors.errorcode.ErrorCodes;
import com.hwans.screenshareserver.common.errors.exception.RestApiException;
import com.hwans.screenshareserver.common.security.RoleType;
import com.hwans.screenshareserver.common.security.jwt.JwtStatus;
import com.hwans.screenshareserver.common.security.jwt.JwtTokenProvider;
import com.hwans.screenshareserver.dto.common.CollectionDto;
import com.hwans.screenshareserver.dto.common.SliceDto;
import com.hwans.screenshareserver.dto.sharing.*;
import com.hwans.screenshareserver.entity.sharing.SharingChannel;
import com.hwans.screenshareserver.entity.sharing.SharingMessage;
import com.hwans.screenshareserver.entity.sharing.SharingUser;
import com.hwans.screenshareserver.mapper.SharingMapper;
import com.hwans.screenshareserver.repository.sharing.SharingChannelRepository;
import com.hwans.screenshareserver.repository.sharing.SharingMessageRepository;
import com.hwans.screenshareserver.repository.sharing.SharingUserRepository;
import com.hwans.screenshareserver.service.authentication.UserAuthenticationDetails;
import com.nimbusds.oauth2.sdk.util.StringUtils;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.data.domain.PageRequest;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class SharingServiceImpl implements SharingService, UserDetailsService {
    private static final int MAX_MESSAGE_PAGE_SIZE = 100;

    private final SharingChannelRepository sharingChannelRepository;
    private final SharingUserRepository sharingUserRepository;
    private final SharingMessageRepository sharingMessageRepository;
    private final SharingMapper sharingMapper;
    private final JwtTokenProvider jwtTokenProvider;
    private final PasswordEncoder passwordEncoder;
    private final PasswordAttemptLimiter passwordAttemptLimiter;
    private final SharingWebSocketHandler sharingWebSocketHandler;

    @Override
    @Transactional
    public CreateChannelResponseDto createChannel(CreateChannelRequestDto createChannelRequestDto) {
        var savedChannel = sharingChannelRepository.save(sharingMapper.toEntity(createChannelRequestDto));
        var savedUser = sharingUserRepository.save(SharingUser.builder().role(RoleType.HOST.getName()).channel(savedChannel).build());

        savedChannel.setHost(savedUser);
        savedUser.setChannel(savedChannel);
        savedUser.setToken(jwtTokenProvider.createHostToken(savedUser.getId(), savedChannel.getId()));

        return CreateChannelResponseDto
                .builder()
                .userId(savedUser.getId())
                .channelId(savedChannel.getId())
                .hostToken(savedUser.getToken())
                .build();
    }

    @Override
    @Transactional
    public JoinChannelResponseDto joinChannel(UUID channelId, JoinChannelRequestDto joinChannelRequestDto, String clientAddress) {
        var channel = sharingChannelRepository
                .findById(channelId)
                .orElseThrow(() -> new RestApiException(ErrorCodes.NotFound.NOT_FOUND));

        // A null stored password means the channel has no password; otherwise verify it.
        if (channel.getPassword() != null) {
            checkPassword(channel, joinChannelRequestDto.getPassword(), clientAddress);
        }

        var savedGuestUser = sharingUserRepository.save(SharingUser
                .builder()
                .role(RoleType.GUEST.getName())
                .channel(channel)
                .build());
        savedGuestUser.setToken(jwtTokenProvider.createGuestToken(savedGuestUser.getId(), channelId));

        return JoinChannelResponseDto
                .builder()
                .userId(savedGuestUser.getId())
                .channelId(savedGuestUser.getChannel().getId())
                .guestToken(savedGuestUser.getToken())
                .title(channel.getTitle())
                .build();
    }

    private void checkPassword(SharingChannel channel, String password, String clientAddress) {
        if (password == null || password.isBlank()) {
            // Not a guess: this is how a client finds out that it has to ask for the password.
            throw new RestApiException(ErrorCodes.Unauthorized.UNAUTHORIZED);
        }
        if (passwordAttemptLimiter.isBlocked(channel.getId(), clientAddress)) {
            throw new RestApiException(ErrorCodes.TooManyRequests.TOO_MANY_REQUESTS);
        }
        if (!passwordEncoder.matches(password, channel.getPassword())) {
            passwordAttemptLimiter.failed(channel.getId(), clientAddress);
            throw new RestApiException(ErrorCodes.Unauthorized.UNAUTHORIZED);
        }
    }

    @Override
    @Transactional
    public SimpleMessageDto writeMessage(UUID authorUserId, CreateMessageRequestDto createMessageRequestDto) {
        var authorUser = sharingUserRepository
                .findById(authorUserId)
                .orElseThrow(() -> new RestApiException(ErrorCodes.NotFound.NOT_FOUND));

        var savedMessage = sharingMessageRepository.save(SharingMessage
                .builder()
                .message(createMessageRequestDto.getMessage())
                .author(authorUser)
                .build());
        var simpleMessageDto = sharingMapper.entityToSimpleMessageDto(savedMessage);
        sharingWebSocketHandler.broadcastNewMessage(authorUser.getChannel().getId(), simpleMessageDto);
        return simpleMessageDto;
    }

    @Override
    public SliceDto<SimpleMessageDto> getMessages(UUID channelId, Optional<UUID> cursorId, int size) {
        size = Math.max(1, Math.min(size, MAX_MESSAGE_PAGE_SIZE));
        List<SharingMessage> foundMessages;
        if (cursorId.isPresent()) {
            var foundCursorMessage = sharingMessageRepository
                    .findById(cursorId.get())
                    .orElseThrow(() -> new RestApiException(ErrorCodes.NotFound.NOT_FOUND));
            foundMessages = sharingMessageRepository.findByIdLessThanOrderByIdDesc(channelId, foundCursorMessage.getId(), foundCursorMessage.getCreatedAt(), PageRequest.of(0, size + 1));
        } else {
            foundMessages = sharingMessageRepository.findAllByOrderByIdDesc(channelId, PageRequest.of(0, size + 1));
        }
        var last = foundMessages.size() <= size;
        return SliceDto.<SimpleMessageDto>builder()
                .data(foundMessages.stream().limit(size).map(sharingMapper::entityToSimpleMessageDto).toList())
                .size((int) foundMessages.stream().limit(size).count())
                .empty(foundMessages.isEmpty())
                .first(cursorId.isEmpty())
                .last(last)
                .cursorId(last ? null : foundMessages.stream().limit(size).skip(size - 1).findFirst().map(SharingMessage::getId).orElse(null))
                .build();
    }

    @Override
    public CollectionDto<ChannelUserDto> getUsers(UUID channelId) {
        var result = sharingWebSocketHandler.getChannelUsers(channelId);
        if(result == null) {
            throw new RestApiException(ErrorCodes.NotFound.NOT_FOUND);
        }

        // Enrich the in-memory session list with nicknames from the database.
        var userIds = result.getData().stream().map(ChannelUserDto::getId).toList();
        var nicknameById = sharingUserRepository.findAllById(userIds).stream()
                .filter(user -> user.getNickname() != null)
                .collect(Collectors.toMap(SharingUser::getId, SharingUser::getNickname));

        var enriched = result.getData().stream()
                .map(user -> ChannelUserDto.builder()
                        .id(user.getId())
                        .roleType(user.getRoleType())
                        .nickname(nicknameById.get(user.getId()))
                        .build())
                .toList();

        return CollectionDto.<ChannelUserDto>builder()
                .data(enriched)
                .size(enriched.size())
                .build();
    }

    @Override
    @Transactional
    public ChannelUserDto updateNickname(UUID userId, String nickname) {
        var user = sharingUserRepository
                .findById(userId)
                .orElseThrow(() -> new RestApiException(ErrorCodes.NotFound.NOT_FOUND));

        var trimmed = (nickname == null || nickname.isBlank()) ? null : nickname.trim();

        // Reject a nickname already used by another active user in the channel.
        if (trimmed != null) {
            var channelId = user.getChannel().getId();
            var otherActiveIds = sharingWebSocketHandler.getChannelUserIds(channelId).stream()
                    .filter(id -> !id.equals(userId))
                    .toList();
            var duplicated = sharingUserRepository.findAllById(otherActiveIds).stream()
                    .anyMatch(other -> trimmed.equalsIgnoreCase(other.getNickname()));
            if (duplicated) {
                throw new RestApiException(ErrorCodes.Conflict.CONFLICT);
            }
        }

        user.setNickname(trimmed);

        var updatedUser = ChannelUserDto.builder()
                .id(user.getId())
                .roleType(RoleType.fromName(user.getRole()))
                .nickname(trimmed)
                .build();
        sharingWebSocketHandler.broadcastUserUpdated(user.getChannel().getId(), updatedUser);
        return updatedUser;
    }

    @Override
    public CollectionDto<PublicChannelDto> getPublicChannels() {
        // Only list public channels that currently have a connected host.
        var activeChannelIds = sharingWebSocketHandler.getActiveChannelIdsWithHost();
        var publicChannels = sharingChannelRepository.findPublicChannels().stream()
                .filter(channel -> activeChannelIds.contains(channel.getId()))
                .map(channel -> PublicChannelDto.builder()
                        .channelId(channel.getId())
                        .title(channel.getTitle())
                        .hasPassword(channel.getPassword() != null)
                        .userCount(sharingWebSocketHandler.getChannelUserCount(channel.getId()))
                        .createdAt(channel.getCreatedAt())
                        .build())
                .toList();

        return CollectionDto.<PublicChannelDto>builder()
                .data(publicChannels)
                .size(publicChannels.size())
                .build();
    }

    @Override
    public UserDetails loadUserByUsername(String username) throws UsernameNotFoundException {
        return sharingUserRepository
                .findById(UUID.fromString(username))
                .map(this::createAuthenticationDetails)
                .orElseThrow(() -> new RestApiException(ErrorCodes.NotFound.NOT_FOUND));
    }

    private UserAuthenticationDetails createAuthenticationDetails(SharingUser sharingUser) {
        var authorities =
                Collections.singletonList(new SimpleGrantedAuthority(sharingUser.getRole()));
        return new UserAuthenticationDetails(
                sharingUser.getId(),
                sharingUser.getChannel().getId(),
                authorities);
    }

    @Bean
    public Function<UserDetails, UserAuthenticationDetails> fetchCurrentUserAuthenticationDetails() {
        return (principal -> {
            if (principal == null)
                throw new RestApiException(ErrorCodes.Unauthorized.UNAUTHORIZED);

            UUID userId = UUID.fromString(principal.getUsername());
            if (sharingWebSocketHandler.isRemoved(userId)) {
                throw new RestApiException(ErrorCodes.Unauthorized.UNAUTHORIZED);
            }
            return sharingUserRepository
                    .findById(userId)
                    .map(this::createAuthenticationDetails)
                    .orElseThrow(() -> new RestApiException(ErrorCodes.NotFound.NOT_FOUND));
        });
    }
}
