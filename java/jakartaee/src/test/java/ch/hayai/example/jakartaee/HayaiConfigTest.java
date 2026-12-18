package ch.hayai.example.jakartaee;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HayaiConfigTest {

    @Test
    void defaultsPointAtHayaiProduction() {
        HayaiConfig config = new HayaiConfig(Map.of(
                "HAYAI_CLIENT_ID", "id",
                "HAYAI_SERVICE_ACCOUNT", "account",
                "HAYAI_APP_PASSWORD", "password"));
        assertEquals("https://app.hayai.ch", config.apiUrl());
        assertEquals("https://auth.hayai.ch/application/o/token/", config.tokenUrl());
        assertEquals("hayai:detect hayai:validate hayai:parse hayai:convert", config.scopes());
    }

    @Test
    void optionalVariablesOverrideDefaults() {
        HayaiConfig config = new HayaiConfig(Map.of(
                "HAYAI_CLIENT_ID", "id",
                "HAYAI_SERVICE_ACCOUNT", "account",
                "HAYAI_APP_PASSWORD", "password",
                "HAYAI_API_URL", "https://app.example.test/",
                "HAYAI_TOKEN_URL", "https://auth.example.test/token/",
                "HAYAI_SCOPES", "hayai:detect"));
        // Trailing slash is stripped so apiUrl + "/api/v1/..." stays well-formed.
        assertEquals("https://app.example.test", config.apiUrl());
        assertEquals("https://auth.example.test/token/", config.tokenUrl());
        assertEquals("hayai:detect", config.scopes());
    }

    @Test
    void missingRequiredVariableFailsFastNamingTheVariable() {
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> new HayaiConfig(Map.of("HAYAI_CLIENT_ID", "id")));
        assertTrue(e.getMessage().contains("HAYAI_SERVICE_ACCOUNT"), e.getMessage());
    }
}
