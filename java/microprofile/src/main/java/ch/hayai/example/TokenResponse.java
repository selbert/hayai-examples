package ch.hayai.example;

import jakarta.json.bind.annotation.JsonbProperty;

/**
 * The token endpoint's JSON response, mapped by JSON-B (provided by the
 * runtime; Yasson in tests).
 *
 * <p>Only {@code access_token} and {@code expires_in} are needed by
 * {@link TokenProvider}; {@code token_type} and {@code scope} are mapped
 * as well so a mismatch is visible while debugging. Never log an instance
 * of this class: {@code access_token} is a bearer credential.
 */
public class TokenResponse {

    @JsonbProperty("access_token")
    private String accessToken;

    @JsonbProperty("token_type")
    private String tokenType;

    /** Lifetime of the access token in seconds, from issuance. */
    @JsonbProperty("expires_in")
    private long expiresInSeconds;

    @JsonbProperty("scope")
    private String scope;

    /** Required by JSON-B. */
    public TokenResponse() {
    }

    public TokenResponse(String accessToken, String tokenType,
                         long expiresInSeconds, String scope) {
        this.accessToken = accessToken;
        this.tokenType = tokenType;
        this.expiresInSeconds = expiresInSeconds;
        this.scope = scope;
    }

    public String getAccessToken() {
        return accessToken;
    }

    public void setAccessToken(String accessToken) {
        this.accessToken = accessToken;
    }

    public String getTokenType() {
        return tokenType;
    }

    public void setTokenType(String tokenType) {
        this.tokenType = tokenType;
    }

    public long getExpiresInSeconds() {
        return expiresInSeconds;
    }

    public void setExpiresInSeconds(long expiresInSeconds) {
        this.expiresInSeconds = expiresInSeconds;
    }

    public String getScope() {
        return scope;
    }

    public void setScope(String scope) {
        this.scope = scope;
    }
}
