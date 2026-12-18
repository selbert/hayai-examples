package ch.hayai.example;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.core.Form;
import java.time.Clock;
import java.time.Instant;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.eclipse.microprofile.rest.client.inject.RestClient;

/**
 * Acquires the Hayai access token and caches it until shortly before it
 * expires.
 *
 * <p>Why this class exists at all: MicroProfile has no OIDC client
 * specification, so no standard MicroProfile component performs the
 * {@code client_credentials} exchange for you (MicroProfile JWT
 * Authentication is server-side verification of incoming tokens). The
 * exchange itself is just a typed MicroProfile Rest Client call
 * ({@link TokenClient}); this bean adds the caching around it, so there is
 * one token request per token lifetime, never one per document.
 *
 * <p>Credentials come from MicroProfile Config, which
 * {@code META-INF/microprofile-config.properties} maps from the
 * {@code HAYAI_CLIENT_ID}, {@code HAYAI_SERVICE_ACCOUNT} and
 * {@code HAYAI_APP_PASSWORD} environment variables. The app password is a
 * secret: it is only ever placed in the token request form, never logged.
 * There is deliberately no provider client secret anywhere in this flow.
 *
 * <p>Thread safety: {@link #accessToken()} is synchronized, so concurrent
 * callers share one token request instead of stampeding the token
 * endpoint when the cached token expires.
 */
@ApplicationScoped
public class TokenProvider {

    /**
     * Refresh this long before the token actually expires, so a token
     * handed out here cannot expire while the API request is in flight.
     * For very short-lived tokens the margin shrinks to half the lifetime
     * (see {@link #accessToken()}).
     */
    static final long REFRESH_MARGIN_SECONDS = 30;

    private final TokenClient tokenClient;
    private final String clientId;
    private final String serviceAccount;
    private final String appPassword;
    private final String scopes;
    private final Clock clock;

    private String cachedToken;
    private Instant refreshAfter;

    @Inject
    public TokenProvider(@RestClient TokenClient tokenClient,
                         @ConfigProperty(name = "hayai.client-id") String clientId,
                         @ConfigProperty(name = "hayai.service-account") String serviceAccount,
                         @ConfigProperty(name = "hayai.app-password") String appPassword,
                         @ConfigProperty(name = "hayai.scopes") String scopes) {
        this(tokenClient, clientId, serviceAccount, appPassword, scopes, Clock.systemUTC());
    }

    /** Package-private so tests can supply a fake client and a fake clock. */
    TokenProvider(TokenClient tokenClient, String clientId, String serviceAccount,
                  String appPassword, String scopes, Clock clock) {
        this.tokenClient = tokenClient;
        this.clientId = clientId;
        this.serviceAccount = serviceAccount;
        this.appPassword = appPassword;
        this.scopes = normalizeScopes(scopes);
        this.clock = clock;
    }

    /**
     * Returns a valid access token, exchanging the app password for a new
     * one only when there is no cached token or the cached token is about
     * to expire.
     *
     * @throws IllegalStateException if the token endpoint returns a
     *         response without a usable token or lifetime; nothing is
     *         cached in that case, so the next call retries
     */
    public synchronized String accessToken() {
        Instant now = clock.instant();
        if (cachedToken != null && now.isBefore(refreshAfter)) {
            return cachedToken;
        }
        TokenResponse response = tokenClient.token(buildTokenForm());
        if (response == null
                || response.getAccessToken() == null
                || response.getAccessToken().isBlank()
                || response.getExpiresInSeconds() <= 0) {
            // Fail closed and cache nothing: a malformed token response
            // must not turn into a Bearer header with a blank token.
            throw new IllegalStateException(
                    "Token endpoint returned no usable access_token/expires_in");
        }
        long lifetime = response.getExpiresInSeconds();
        long margin = Math.min(REFRESH_MARGIN_SECONDS, lifetime / 2);
        cachedToken = response.getAccessToken();
        refreshAfter = now.plusSeconds(lifetime - margin);
        return cachedToken;
    }

    /**
     * The token request form: {@code client_credentials} grant identified
     * by service-account username and app password. Note the deliberate
     * absence of {@code client_secret} -- customers never receive a
     * provider client secret.
     */
    Form buildTokenForm() {
        return new Form()
                .param("grant_type", "client_credentials")
                .param("client_id", clientId)
                .param("username", serviceAccount)
                .param("password", appPassword)
                .param("scope", scopes);
    }

    /**
     * OAuth2 scopes are space-separated on the wire. Accept commas in
     * {@code HAYAI_SCOPES} too (some frameworks configure scopes that way)
     * and normalize to the space-separated form the token endpoint
     * expects.
     */
    static String normalizeScopes(String scopes) {
        return scopes.replace(',', ' ').replaceAll("\\s+", " ").trim();
    }
}
