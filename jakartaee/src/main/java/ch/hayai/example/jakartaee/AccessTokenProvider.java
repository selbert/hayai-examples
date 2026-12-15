package ch.hayai.example.jakartaee;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.core.Form;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * Obtains and caches the Hayai bearer token.
 *
 * <p>Jakarta EE has no standard OAuth2 client-credentials client: Jakarta
 * Security's OpenID Connect support is for browser login of human users, not for
 * machine-to-machine calls. So the token exchange is this small piece of
 * spec-only code: build the form, hand it to a {@link TokenFetcher}, cache the
 * result until shortly before it expires.
 *
 * <p>Hayai machine auth is a {@code client_credentials} grant carrying the
 * service account's username and app password. Note what is <em>not</em> in the
 * form: there is no {@code client_secret} - customers never receive the shared
 * provider secret.
 *
 * <p>Thread-safe: the cached token is held in a volatile field for lock-free
 * reads, and refreshes are serialized with double-checked locking so concurrent
 * callers trigger at most one token request.
 */
@ApplicationScoped
public class AccessTokenProvider {

    /** Refresh this long before the token actually expires. */
    static final Duration DEFAULT_REFRESH_MARGIN = Duration.ofSeconds(30);

    private final HayaiConfig config;
    private final TokenFetcher fetcher;
    private final Clock clock;
    private final Duration refreshMargin;

    private volatile CachedToken cached;

    @Inject
    public AccessTokenProvider(HayaiConfig config, RestTokenFetcher fetcher) {
        this(config, fetcher, Clock.systemUTC(), DEFAULT_REFRESH_MARGIN);
    }

    AccessTokenProvider(HayaiConfig config, TokenFetcher fetcher, Clock clock, Duration refreshMargin) {
        this.config = Objects.requireNonNull(config, "config");
        this.fetcher = Objects.requireNonNull(fetcher, "fetcher");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.refreshMargin = Objects.requireNonNull(refreshMargin, "refreshMargin");
    }

    /** Returns a valid bearer token, fetching a fresh one only when needed. */
    public String accessToken() {
        CachedToken current = cached;
        if (current != null && clock.instant().isBefore(current.refreshAt())) {
            return current.value();
        }
        synchronized (this) {
            current = cached;
            Instant now = clock.instant();
            if (current != null && now.isBefore(current.refreshAt())) {
                return current.value();
            }
            TokenFetcher.TokenResponse response = fetcher.fetch(tokenRequestForm());
            Instant fetchedAt = clock.instant();
            long lifetimeSeconds = Math.max(1, response.expiresInSeconds());
            // For very short-lived tokens, refresh halfway through the lifetime
            // instead of immediately (margin larger than the lifetime).
            long marginSeconds = Math.min(refreshMargin.toSeconds(), lifetimeSeconds / 2);
            Instant refreshAt = fetchedAt.plusSeconds(lifetimeSeconds - marginSeconds);
            cached = new CachedToken(response.accessToken(), refreshAt);
            return response.accessToken();
        }
    }

    /**
     * The exact form sent to the token endpoint. Package-private so tests can
     * assert on it directly (in particular: no {@code client_secret}).
     */
    Form tokenRequestForm() {
        return new Form()
                .param("grant_type", "client_credentials")
                .param("client_id", config.clientId())
                .param("username", config.serviceAccount())
                .param("password", config.appPassword())
                .param("scope", config.scopes());
    }

    private record CachedToken(String value, Instant refreshAt) {
    }
}
