package ch.hayai.example;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import jakarta.ws.rs.core.Form;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Token caching, expiry and form construction, tested with a fake token
 * client and a fake clock -- no server, no network.
 */
class TokenProviderTest {

    private static final String SCOPES =
            "hayai:detect hayai:validate hayai:parse hayai:convert";

    /** Records every form it receives and hands out token-1, token-2, ... */
    private static final class FakeTokenClient implements TokenClient {
        final List<Form> forms = new ArrayList<>();
        long expiresInSeconds = 3600;

        @Override
        public TokenResponse token(Form form) {
            forms.add(form);
            return new TokenResponse(
                    "token-" + forms.size(), "Bearer", expiresInSeconds, SCOPES);
        }
    }

    private static final class MutableClock extends Clock {
        private Instant instant = Instant.parse("2026-01-01T00:00:00Z");

        void advanceSeconds(long seconds) {
            instant = instant.plusSeconds(seconds);
        }

        @Override
        public Instant instant() {
            return instant;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }

    private static TokenProvider provider(FakeTokenClient client, MutableClock clock) {
        return new TokenProvider(client, "test-client", "test-service-account",
                "test-app-password", SCOPES, clock);
    }

    @Test
    void cachesTokenUntilShortlyBeforeExpiry() {
        FakeTokenClient client = new FakeTokenClient();
        MutableClock clock = new MutableClock();
        TokenProvider provider = provider(client, clock);

        assertEquals("token-1", provider.accessToken());
        assertEquals("token-1", provider.accessToken());
        assertEquals(1, client.forms.size(), "second call must hit the cache");

        // Still cached one second before the refresh margin starts
        // (3600s lifetime - 30s margin = refresh after 3570s).
        clock.advanceSeconds(3569);
        assertEquals("token-1", provider.accessToken());
        assertEquals(1, client.forms.size());

        // Inside the margin: a fresh token is exchanged before the old
        // one actually expires.
        clock.advanceSeconds(2);
        assertEquals("token-2", provider.accessToken());
        assertEquals(2, client.forms.size());

        // And the new token is cached again.
        assertEquals("token-2", provider.accessToken());
        assertEquals(2, client.forms.size());
    }

    @Test
    void shortLivedTokenStillGetsCachedForHalfItsLifetime() {
        FakeTokenClient client = new FakeTokenClient();
        client.expiresInSeconds = 10; // shorter than the 30s margin
        MutableClock clock = new MutableClock();
        TokenProvider provider = provider(client, clock);

        assertEquals("token-1", provider.accessToken());
        clock.advanceSeconds(4);
        assertEquals("token-1", provider.accessToken());
        assertEquals(1, client.forms.size());

        clock.advanceSeconds(2); // 6s in, past the halved margin
        assertEquals("token-2", provider.accessToken());
        assertEquals(2, client.forms.size());
    }

    @Test
    void tokenFormCarriesUsernameAndAppPasswordAndNoClientSecret() {
        FakeTokenClient client = new FakeTokenClient();
        TokenProvider provider = provider(client, new MutableClock());

        provider.accessToken();

        assertEquals(1, client.forms.size());
        Form form = client.forms.get(0);
        assertEquals("client_credentials", form.asMap().getFirst("grant_type"));
        assertEquals("test-client", form.asMap().getFirst("client_id"));
        assertEquals("test-service-account", form.asMap().getFirst("username"));
        assertEquals("test-app-password", form.asMap().getFirst("password"));
        assertEquals(SCOPES, form.asMap().getFirst("scope"));
        // Customers never receive a provider client secret, so the form
        // must not contain one -- and must contain nothing else either.
        assertFalse(form.asMap().containsKey("client_secret"));
        assertEquals(
                Set.of("grant_type", "client_id", "username", "password", "scope"),
                form.asMap().keySet());
    }

    @Test
    void commaSeparatedScopesAreNormalizedToSpaceSeparated() {
        FakeTokenClient client = new FakeTokenClient();
        TokenProvider provider = new TokenProvider(client, "test-client",
                "test-service-account", "test-app-password",
                "hayai:detect,hayai:convert", new MutableClock());

        provider.accessToken();

        assertEquals("hayai:detect hayai:convert",
                client.forms.get(0).asMap().getFirst("scope"));
    }

    @Test
    void unusableTokenResponseFailsClosedAndIsNotCached() {
        List<TokenResponse> responses = new ArrayList<>(List.of(
                new TokenResponse(" ", "Bearer", 3600, SCOPES),
                new TokenResponse("token-x", "Bearer", 0, SCOPES),
                new TokenResponse("token-good", "Bearer", 3600, SCOPES)));
        TokenClient flaky = form -> responses.remove(0);
        TokenProvider provider = new TokenProvider(flaky, "test-client",
                "test-service-account", "test-app-password", SCOPES,
                new MutableClock());

        assertThrows(IllegalStateException.class, provider::accessToken);
        assertThrows(IllegalStateException.class, provider::accessToken);
        // Nothing bogus was cached: the next call retries and succeeds.
        assertEquals("token-good", provider.accessToken());
    }
}
