package ch.hayai.example.jakartaee;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.json.Json;
import jakarta.json.JsonObject;
import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.ClientBuilder;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.core.Form;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import java.io.StringReader;
import java.util.Objects;

/**
 * The production {@link TokenFetcher}: a Jakarta REST client POST of the form to
 * the token endpoint, with the JSON response parsed via JSON-P. Both are part of
 * the Jakarta EE platform, so the server provides the implementations.
 */
@ApplicationScoped
public class RestTokenFetcher implements TokenFetcher {

    /** Used when the token response carries no {@code expires_in}. */
    static final long DEFAULT_EXPIRES_IN_SECONDS = 300;

    private final HayaiConfig config;

    @Inject
    public RestTokenFetcher(HayaiConfig config) {
        this.config = Objects.requireNonNull(config, "config");
    }

    @Override
    public TokenResponse fetch(Form form) {
        // A fresh client per fetch keeps this example simple; token fetches are
        // rare because AccessTokenProvider caches. A busy production client would
        // instead keep one Client for the application's lifetime.
        try (Client client = ClientBuilder.newClient();
             Response response = client.target(config.tokenUrl())
                     .request(MediaType.APPLICATION_JSON_TYPE)
                     .post(Entity.entity(form, MediaType.APPLICATION_FORM_URLENCODED_TYPE))) {
            String body = response.readEntity(String.class);
            if (response.getStatus() / 100 != 2) {
                // Status + body only: never echo the request form, it contains
                // the app password.
                throw new IllegalStateException(
                        "Hayai token request failed with HTTP " + response.getStatus()
                                + ": " + abbreviate(body));
            }
            return parse(body);
        }
    }

    /** Parses {@code {"access_token": "...", "expires_in": 3600, ...}}. */
    static TokenResponse parse(String json) {
        JsonObject object;
        try (var reader = Json.createReader(new StringReader(json))) {
            object = reader.readObject();
        } catch (RuntimeException e) {
            throw new IllegalStateException("Could not parse Hayai token response as JSON", e);
        }
        String accessToken = object.getString("access_token", null);
        if (accessToken == null || accessToken.isBlank()) {
            throw new IllegalStateException("Hayai token response contains no access_token");
        }
        String tokenType = object.getString("token_type", "Bearer");
        if (!"Bearer".equalsIgnoreCase(tokenType)) {
            throw new IllegalStateException("Unexpected Hayai token_type: " + tokenType);
        }
        long expiresIn = object.getJsonNumber("expires_in") != null
                ? object.getJsonNumber("expires_in").longValue()
                : DEFAULT_EXPIRES_IN_SECONDS;
        return new TokenResponse(accessToken, expiresIn);
    }

    private static String abbreviate(String body) {
        if (body == null) {
            return "";
        }
        return body.length() <= 500 ? body : body.substring(0, 500) + "...";
    }
}
