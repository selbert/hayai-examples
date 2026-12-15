package ch.hayai.example;

import static org.junit.jupiter.api.Assertions.assertEquals;

import jakarta.json.bind.Jsonb;
import jakarta.json.bind.JsonbBuilder;
import org.junit.jupiter.api.Test;

/**
 * The token endpoint's snake_case JSON must map onto {@link TokenResponse}
 * via JSON-B (Yasson + Parsson JSON-P on the test classpath; the runtime
 * provides its own implementation). No server, no network.
 */
class TokenResponseTest {

    @Test
    void mapsTokenEndpointJson() throws Exception {
        String json = """
                {
                  "access_token": "eyJ.test.token",
                  "token_type": "Bearer",
                  "expires_in": 3600,
                  "scope": "hayai:detect hayai:convert"
                }
                """;

        try (Jsonb jsonb = JsonbBuilder.create()) {
            TokenResponse response = jsonb.fromJson(json, TokenResponse.class);
            assertEquals("eyJ.test.token", response.getAccessToken());
            assertEquals("Bearer", response.getTokenType());
            assertEquals(3600, response.getExpiresInSeconds());
            assertEquals("hayai:detect hayai:convert", response.getScope());
        }
    }
}
