package ch.hayai.example.jakartaee;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Parsing only - the HTTP call itself is exercised against the real Hayai token
 * endpoint when you run the example. JSON-P implementation in tests: Parsson
 * (test scope); on a server the platform provides it.
 */
class RestTokenFetcherTest {

    @Test
    void parsesAccessTokenAndExpiry() {
        TokenFetcher.TokenResponse token = RestTokenFetcher.parse(
                "{\"access_token\":\"abc123\",\"token_type\":\"Bearer\",\"expires_in\":3600}");
        assertEquals("abc123", token.accessToken());
        assertEquals(3600, token.expiresInSeconds());
    }

    @Test
    void missingExpiresInFallsBackToDefault() {
        TokenFetcher.TokenResponse token = RestTokenFetcher.parse(
                "{\"access_token\":\"abc123\",\"token_type\":\"Bearer\"}");
        assertEquals(RestTokenFetcher.DEFAULT_EXPIRES_IN_SECONDS, token.expiresInSeconds());
    }

    @Test
    void missingAccessTokenIsRejected() {
        assertThrows(IllegalStateException.class,
                () -> RestTokenFetcher.parse("{\"token_type\":\"Bearer\",\"expires_in\":60}"));
    }

    @Test
    void nonBearerTokenTypeIsRejected() {
        assertThrows(IllegalStateException.class,
                () -> RestTokenFetcher.parse(
                        "{\"access_token\":\"abc123\",\"token_type\":\"MAC\",\"expires_in\":60}"));
    }

    @Test
    void invalidJsonIsRejected() {
        assertThrows(IllegalStateException.class,
                () -> RestTokenFetcher.parse("not json"));
    }
}
