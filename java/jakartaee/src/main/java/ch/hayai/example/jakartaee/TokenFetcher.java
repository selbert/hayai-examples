package ch.hayai.example.jakartaee;

import jakarta.ws.rs.core.Form;

/**
 * Seam for the actual token-endpoint call.
 *
 * <p>Production code uses {@link RestTokenFetcher} (Jakarta REST client + JSON-P);
 * tests supply a lambda that records the {@link Form} it was given, so the form
 * parameters, caching and expiry logic can be verified without any network.
 */
@FunctionalInterface
public interface TokenFetcher {

    /**
     * POSTs {@code form} to the token endpoint and returns the parsed token.
     *
     * @throws IllegalStateException if the endpoint rejects the request or the
     *                               response cannot be parsed
     */
    TokenResponse fetch(Form form);

    /** A parsed OAuth2 token response: the bearer token and its lifetime. */
    record TokenResponse(String accessToken, long expiresInSeconds) {
    }
}
