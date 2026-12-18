package ch.hayai.example.jakartaee;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.util.Map;
import java.util.Objects;

/**
 * Configuration read from environment variables.
 *
 * <p>Jakarta EE has no standard configuration API (that is MicroProfile Config,
 * which this example deliberately avoids), so plain {@link System#getenv()} it is.
 * Reading it in one small CDI bean keeps the rest of the code testable: tests pass
 * a map instead of touching the process environment.
 *
 * <p>Required: {@code HAYAI_CLIENT_ID}, {@code HAYAI_SERVICE_ACCOUNT},
 * {@code HAYAI_APP_PASSWORD}. Optional: {@code HAYAI_API_URL},
 * {@code HAYAI_TOKEN_URL}, {@code HAYAI_SCOPES}. There is intentionally no
 * client-secret setting: Hayai machine auth does not use a provider client secret.
 */
@ApplicationScoped
public class HayaiConfig {

    public static final String DEFAULT_API_URL = "https://app.hayai.ch";
    public static final String DEFAULT_TOKEN_URL = "https://auth.hayai.ch/application/o/token/";
    public static final String DEFAULT_SCOPES =
            "hayai:detect hayai:validate hayai:parse hayai:convert";

    private final String clientId;
    private final String serviceAccount;
    private final String appPassword;
    private final String apiUrl;
    private final String tokenUrl;
    private final String scopes;

    @Inject
    public HayaiConfig() {
        this(System.getenv());
    }

    HayaiConfig(Map<String, String> env) {
        this(
                required(env, "HAYAI_CLIENT_ID"),
                required(env, "HAYAI_SERVICE_ACCOUNT"),
                required(env, "HAYAI_APP_PASSWORD"),
                optional(env, "HAYAI_API_URL", DEFAULT_API_URL),
                optional(env, "HAYAI_TOKEN_URL", DEFAULT_TOKEN_URL),
                optional(env, "HAYAI_SCOPES", DEFAULT_SCOPES));
    }

    HayaiConfig(String clientId, String serviceAccount, String appPassword,
                String apiUrl, String tokenUrl, String scopes) {
        this.clientId = Objects.requireNonNull(clientId, "clientId");
        this.serviceAccount = Objects.requireNonNull(serviceAccount, "serviceAccount");
        this.appPassword = Objects.requireNonNull(appPassword, "appPassword");
        this.apiUrl = stripTrailingSlash(Objects.requireNonNull(apiUrl, "apiUrl"));
        this.tokenUrl = Objects.requireNonNull(tokenUrl, "tokenUrl");
        this.scopes = Objects.requireNonNull(scopes, "scopes");
    }

    private static String required(Map<String, String> env, String name) {
        String value = env.get(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(
                    "Missing required environment variable " + name
                            + " - see README.md for how to obtain Hayai API credentials");
        }
        return value.trim();
    }

    private static String optional(Map<String, String> env, String name, String defaultValue) {
        String value = env.get(name);
        return (value == null || value.isBlank()) ? defaultValue : value.trim();
    }

    private static String stripTrailingSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    public String clientId() {
        return clientId;
    }

    public String serviceAccount() {
        return serviceAccount;
    }

    /** The service account's app password. Never log this value. */
    public String appPassword() {
        return appPassword;
    }

    public String apiUrl() {
        return apiUrl;
    }

    public String tokenUrl() {
        return tokenUrl;
    }

    public String scopes() {
        return scopes;
    }
}
