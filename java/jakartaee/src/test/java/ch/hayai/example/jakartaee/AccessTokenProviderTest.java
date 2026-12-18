package ch.hayai.example.jakartaee;

import jakarta.ws.rs.core.Form;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * No server, no network: the token endpoint is replaced by a lambda through the
 * {@link TokenFetcher} seam, and time is controlled with a mutable clock.
 */
class AccessTokenProviderTest {

    private static HayaiConfig testConfig() {
        return new HayaiConfig(Map.of(
                "HAYAI_CLIENT_ID", "test-client-id",
                "HAYAI_SERVICE_ACCOUNT", "test-service-account",
                "HAYAI_APP_PASSWORD", "test-app-password"));
    }

    @Test
    void tokenFormCarriesClientCredentialsGrantWithoutClientSecret() {
        List<Form> sent = new ArrayList<>();
        AccessTokenProvider provider = new AccessTokenProvider(
                testConfig(),
                form -> {
                    sent.add(form);
                    return new TokenFetcher.TokenResponse("token-1", 3600);
                },
                Clock.systemUTC(), Duration.ofSeconds(30));

        assertEquals("token-1", provider.accessToken());

        assertEquals(1, sent.size());
        Map<String, List<String>> params = sent.get(0).asMap();
        assertEquals(List.of("client_credentials"), params.get("grant_type"));
        assertEquals(List.of("test-client-id"), params.get("client_id"));
        assertEquals(List.of("test-service-account"), params.get("username"));
        assertEquals(List.of("test-app-password"), params.get("password"));
        assertEquals(List.of("hayai:detect hayai:validate hayai:parse hayai:convert"),
                params.get("scope"));
        // Hayai machine auth must never send a provider client secret.
        assertFalse(params.containsKey("client_secret"),
                "token form must not contain client_secret");
        assertEquals(5, params.size(), "unexpected extra form parameters: " + params.keySet());
    }

    @Test
    void tokenIsCachedUntilShortlyBeforeExpiry() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-15T12:00:00Z"));
        AtomicInteger fetches = new AtomicInteger();
        AccessTokenProvider provider = new AccessTokenProvider(
                testConfig(),
                form -> new TokenFetcher.TokenResponse(
                        "token-" + fetches.incrementAndGet(), 3600),
                clock, Duration.ofSeconds(30));

        assertEquals("token-1", provider.accessToken());
        assertEquals("token-1", provider.accessToken());

        // 31 seconds before expiry: still outside the 30s refresh margin.
        clock.advance(Duration.ofSeconds(3600 - 31));
        assertEquals("token-1", provider.accessToken());
        assertEquals(1, fetches.get());

        // Inside the refresh margin (29s before expiry): fetch a fresh token
        // rather than handing out one that may expire in flight.
        clock.advance(Duration.ofSeconds(2));
        assertEquals("token-2", provider.accessToken());
        assertEquals(2, fetches.get());
    }

    @Test
    void shortLivedTokenRefreshesHalfwayThroughItsLifetime() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-15T12:00:00Z"));
        AtomicInteger fetches = new AtomicInteger();
        AccessTokenProvider provider = new AccessTokenProvider(
                testConfig(),
                form -> new TokenFetcher.TokenResponse(
                        "token-" + fetches.incrementAndGet(), 10),
                clock, Duration.ofSeconds(30));

        // Lifetime (10s) is shorter than the margin (30s): the token must still
        // be cached for a while instead of refetching on every call.
        assertEquals("token-1", provider.accessToken());
        clock.advance(Duration.ofSeconds(4));
        assertEquals("token-1", provider.accessToken());
        clock.advance(Duration.ofSeconds(2)); // 6s in, past the halfway point
        assertEquals("token-2", provider.accessToken());
        assertEquals(2, fetches.get());
    }

    @Test
    void concurrentCallersTriggerOnlyOneFetch() throws Exception {
        AtomicInteger fetches = new AtomicInteger();
        AccessTokenProvider provider = new AccessTokenProvider(
                testConfig(),
                form -> {
                    fetches.incrementAndGet();
                    try {
                        Thread.sleep(50); // widen the race window
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return new TokenFetcher.TokenResponse("token-1", 3600);
                },
                Clock.systemUTC(), Duration.ofSeconds(30));

        int threads = 8;
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<String>> results = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                results.add(executor.submit(() -> {
                    start.await();
                    return provider.accessToken();
                }));
            }
            start.countDown();
            for (Future<String> result : results) {
                assertEquals("token-1", result.get(10, TimeUnit.SECONDS));
            }
        } finally {
            executor.shutdownNow();
        }
        assertEquals(1, fetches.get());
    }

    /** A clock tests can advance by hand. */
    private static final class MutableClock extends Clock {
        private Instant instant;

        MutableClock(Instant instant) {
            this.instant = instant;
        }

        void advance(Duration duration) {
            instant = instant.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}
