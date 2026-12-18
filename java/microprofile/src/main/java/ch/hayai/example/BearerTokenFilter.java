package ch.hayai.example;

import jakarta.enterprise.inject.spi.CDI;
import jakarta.inject.Inject;
import jakarta.ws.rs.client.ClientRequestContext;
import jakarta.ws.rs.client.ClientRequestFilter;
import jakarta.ws.rs.core.HttpHeaders;
import java.io.IOException;

/**
 * Attaches {@code Authorization: Bearer <jwt>} to every request made
 * through {@link HayaiClient} (registered there with
 * {@code @RegisterProvider}).
 *
 * <p>The JWT comes from {@link TokenProvider}, which caches it until
 * shortly before expiry, so this filter normally does no network call at
 * all. The header is <em>put</em>, not added, so a stale or caller-supplied
 * {@code Authorization} header can never end up next to ours.
 *
 * <p>Never log the header value: it is a bearer credential.
 */
public class BearerTokenFilter implements ClientRequestFilter {

    @Inject
    TokenProvider tokenProvider;

    /** Used by the runtime when it instantiates the provider itself. */
    public BearerTokenFilter() {
    }

    /** Package-private so tests can supply a provider directly. */
    BearerTokenFilter(TokenProvider tokenProvider) {
        this.tokenProvider = tokenProvider;
    }

    @Override
    public void filter(ClientRequestContext requestContext) throws IOException {
        requestContext.getHeaders().putSingle(
                HttpHeaders.AUTHORIZATION, "Bearer " + tokenProvider().accessToken());
    }

    private TokenProvider tokenProvider() {
        if (tokenProvider == null) {
            // Some runtimes instantiate JAX-RS providers outside CDI, in
            // which case field injection above never happened. Fall back
            // to a CDI lookup so the filter works either way.
            tokenProvider = CDI.current().select(TokenProvider.class).get();
        }
        return tokenProvider;
    }
}
