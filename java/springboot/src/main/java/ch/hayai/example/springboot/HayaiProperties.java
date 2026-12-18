package ch.hayai.example.springboot;

import java.util.Arrays;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.StringUtils;

/**
 * Hayai connection settings, bound from {@code application.yml}, which in
 * turn reads them from environment variables. No secret is committed:
 * {@code appPassword} arrives only through {@code HAYAI_APP_PASSWORD}.
 *
 * @param apiUrl         Hayai API base URL, e.g. {@code https://app.hayai.ch}
 * @param tokenUrl       token endpoint of the Hayai identity provider
 * @param clientId       OAuth2 client id of the Hayai machine provider
 *                       (an identifier, not a secret)
 * @param serviceAccount username of your per-tenant service account
 * @param appPassword    the app password shown once at API-key creation;
 *                       this is the secret credential
 * @param scopes         comma-separated operation scopes to request, e.g.
 *                       {@code hayai:detect,hayai:convert}
 */
@ConfigurationProperties("hayai")
public record HayaiProperties(
        String apiUrl,
        String tokenUrl,
        String clientId,
        String serviceAccount,
        String appPassword,
        String scopes) {

    /** The requested scopes as a list, in configuration order. */
    public List<String> scopeList() {
        if (!StringUtils.hasText(scopes)) {
            return List.of();
        }
        return Arrays.stream(scopes.split(","))
                .map(String::trim)
                .filter(StringUtils::hasText)
                .toList();
    }

    /**
     * Fails fast with a readable message when a required environment
     * variable is missing, instead of letting the first token request fail
     * with an opaque error from the identity provider.
     */
    public void requireCredentials() {
        require(clientId, "HAYAI_CLIENT_ID");
        require(serviceAccount, "HAYAI_SERVICE_ACCOUNT");
        require(appPassword, "HAYAI_APP_PASSWORD");
    }

    private static void require(String value, String envVar) {
        if (!StringUtils.hasText(value)) {
            throw new IllegalStateException(
                    "Missing required environment variable " + envVar
                            + " (see README: you receive these values when your Hayai API key is created)");
        }
    }
}
