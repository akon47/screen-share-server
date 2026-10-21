package com.hwans.screenshareserver.service.sharing;

import com.hwans.screenshareserver.dto.sharing.TurnCredentialsDto;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Generates short-lived ICE servers (STUN/TURN) using the Cloudflare Realtime TURN service.
 * <p>
 * Cost controls (the free tier is 1,000 GB/month account-wide, then $0.05/GB):
 * <ul>
 *   <li>credentials are only issued to authenticated channel members (enforced by the controller);</li>
 *   <li>one credential set per user is cached and reused for half of its TTL, so a client cannot mint
 *       unlimited credentials;</li>
 *   <li>{@link TurnUsageMonitor} switches to STUN-only once this month's egress reaches the budget.</li>
 * </ul>
 * When no Cloudflare credentials are configured an empty list is returned so the client falls back to its
 * STUN-only configuration.
 */
@Slf4j
@Service
public class TurnService {
    private final RestTemplate restTemplate;
    private final TurnUsageMonitor usageMonitor;
    private final Map<UUID, CachedCredentials> cache = new ConcurrentHashMap<>();

    @Value("${cloudflare.turn.key-id:}")
    private String turnKeyId;

    @Value("${cloudflare.turn.api-token:}")
    private String turnApiToken;

    /** Credential lifetime in seconds; must comfortably exceed a sharing session (default 12 h). */
    @Value("${cloudflare.turn.credential-ttl-seconds:43200}")
    private long credentialTtlSeconds;

    public TurnService(TurnUsageMonitor usageMonitor) {
        this.usageMonitor = usageMonitor;
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(5_000);
        factory.setReadTimeout(10_000);
        this.restTemplate = new RestTemplate(factory);
    }

    public TurnCredentialsDto generateCredentials(UUID userId) {
        if (!StringUtils.hasText(turnKeyId) || !StringUtils.hasText(turnApiToken)) {
            return stunOnly();
        }
        if (!usageMonitor.isRelayAllowed()) {
            return stunOnly();
        }

        var cached = cache.get(userId);
        if (cached != null && !cached.isStale()) {
            return cached.credentials;
        }
        evictStale();

        var url = "https://rtc.live.cloudflare.com/v1/turn/keys/" + turnKeyId + "/credentials/generate-ice-servers";
        var headers = new HttpHeaders();
        headers.setBearerAuth(turnApiToken);
        headers.setContentType(MediaType.APPLICATION_JSON);
        var requestEntity = new HttpEntity<>(Map.of("ttl", credentialTtlSeconds), headers);

        try {
            var response = restTemplate.postForObject(url, requestEntity, TurnCredentialsDto.class);
            if (response != null && response.getIceServers() != null && !response.getIceServers().isEmpty()) {
                cache.put(userId, new CachedCredentials(response, Instant.now().plusSeconds(credentialTtlSeconds / 2)));
                return response;
            }
        } catch (Exception e) {
            log.warn("Failed to generate Cloudflare TURN credentials: {}", e.getMessage());
        }
        return stunOnly();
    }

    private void evictStale() {
        cache.entrySet().removeIf(entry -> entry.getValue().isStale());
    }

    private static TurnCredentialsDto stunOnly() {
        return TurnCredentialsDto.builder().iceServers(List.of()).build();
    }

    private static final class CachedCredentials {
        private final TurnCredentialsDto credentials;
        private final Instant reuseUntil;

        CachedCredentials(TurnCredentialsDto credentials, Instant reuseUntil) {
            this.credentials = credentials;
            this.reuseUntil = reuseUntil;
        }

        boolean isStale() {
            return Instant.now().isAfter(reuseUntil);
        }
    }

}
