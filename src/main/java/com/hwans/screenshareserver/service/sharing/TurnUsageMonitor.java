package com.hwans.screenshareserver.service.sharing;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.Map;

/**
 * Guards the Cloudflare Realtime free tier (1,000 GB of TURN/SFU egress per month, shared by the whole
 * account). When this month's egress reaches {@code cloudflare.turn.monthly-budget-gb} no more TURN
 * credentials are handed out, so the service degrades to STUN-only instead of generating a bill.
 * <p>
 * Usage is read from the Cloudflare GraphQL Analytics API ({@code callsTurnUsageAdaptiveGroups}) with a
 * read-only "Account Analytics Read" token and cached for {@link #CACHE_TTL}. If the API cannot be reached
 * the last snapshot is reused for up to {@link #STALE_LIMIT}; after that relaying is denied (fail closed).
 * When account id or token are not configured the guard is disabled and relaying is always allowed.
 */
@Slf4j
@Component
public class TurnUsageMonitor {
    private static final Duration CACHE_TTL = Duration.ofMinutes(10);
    private static final Duration STALE_LIMIT = Duration.ofHours(2);
    private static final String GRAPHQL_URL = "https://api.cloudflare.com/client/v4/graphql";
    private static final String QUERY =
            "query($account: String!, $since: Time!) { viewer { accounts(filter: {accountTag: $account}) {"
                    + " callsTurnUsageAdaptiveGroups(limit: 1000, filter: {datetimeMinute_geq: $since}) { sum { egressBytes } } } } }";

    private final RestTemplate restTemplate;

    @Value("${cloudflare.turn.account-id:}")
    private String accountId;

    @Value("${cloudflare.turn.analytics-token:}")
    private String analyticsToken;

    @Value("${cloudflare.turn.monthly-budget-gb:800}")
    private double monthlyBudgetGb;

    private volatile Snapshot snapshot;

    public TurnUsageMonitor() {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(5_000);
        factory.setReadTimeout(10_000);
        this.restTemplate = new RestTemplate(factory);
    }

    public boolean isEnabled() {
        return StringUtils.hasText(accountId) && StringUtils.hasText(analyticsToken);
    }

    /** True when TURN credentials may be issued right now. */
    public boolean isRelayAllowed() {
        if (!isEnabled()) {
            return true;
        }
        var current = currentSnapshot();
        if (current == null) {
            log.warn("TURN usage unknown (analytics unavailable) - denying relay to protect the free tier");
            return false;
        }
        var allowed = isWithinBudget(current.getEgressBytes());
        if (!allowed) {
            log.warn("TURN egress this month {} GB >= budget {} GB - relay disabled, STUN only",
                    String.format("%.1f", current.getEgressGb()), monthlyBudgetGb);
        }
        return allowed;
    }

    boolean isWithinBudget(long egressBytes) {
        return egressBytes < monthlyBudgetGb * 1_000_000_000d;
    }

    double getMonthlyBudgetGb() {
        return monthlyBudgetGb;
    }

    /** Current month's snapshot (possibly stale), or null when none could be fetched. */
    public Snapshot currentSnapshot() {
        var now = Instant.now();
        var month = YearMonth.now(ZoneOffset.UTC);
        var existing = snapshot;
        if (existing != null && existing.month.equals(month) && existing.fetchedAt.plus(CACHE_TTL).isAfter(now)) {
            return existing;
        }
        try {
            var fresh = fetch(month);
            snapshot = fresh;
            return fresh;
        } catch (Exception e) {
            log.warn("Failed to fetch Cloudflare TURN usage: {}", e.getMessage());
            if (existing != null && existing.month.equals(month) && existing.fetchedAt.plus(STALE_LIMIT).isAfter(now)) {
                return existing;
            }
            return null;
        }
    }

    private Snapshot fetch(YearMonth month) {
        var since = month.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant().toString();
        var headers = new HttpHeaders();
        headers.setBearerAuth(analyticsToken);
        headers.setContentType(MediaType.APPLICATION_JSON);
        var body = Map.of("query", QUERY, "variables", Map.of("account", accountId, "since", since));
        var response = restTemplate.postForObject(GRAPHQL_URL, new HttpEntity<>(body, headers), JsonNode.class);
        if (response == null) {
            throw new IllegalStateException("empty GraphQL response");
        }
        var errors = response.path("errors");
        if (errors.isArray() && errors.size() > 0) {
            throw new IllegalStateException("GraphQL error: " + errors.get(0).path("message").asText());
        }
        long egress = 0;
        for (var account : response.path("data").path("viewer").path("accounts")) {
            for (var group : account.path("callsTurnUsageAdaptiveGroups")) {
                egress += group.path("sum").path("egressBytes").asLong(0);
            }
        }
        var result = new Snapshot(month, egress, Instant.now());
        log.info("Cloudflare TURN egress {}: {} GB (budget {} GB)", month, String.format("%.3f", result.getEgressGb()), monthlyBudgetGb);
        return result;
    }

    @Getter
    public static final class Snapshot {
        private final YearMonth month;
        private final long egressBytes;
        private final Instant fetchedAt;

        Snapshot(YearMonth month, long egressBytes, Instant fetchedAt) {
            this.month = month;
            this.egressBytes = egressBytes;
            this.fetchedAt = fetchedAt;
        }

        public double getEgressGb() {
            return egressBytes / 1_000_000_000d;
        }
    }
}
