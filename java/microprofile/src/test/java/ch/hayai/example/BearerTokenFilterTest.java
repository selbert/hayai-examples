package ch.hayai.example;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import jakarta.ws.rs.client.ClientRequestContext;
import jakarta.ws.rs.core.Configuration;
import jakarta.ws.rs.core.Cookie;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedHashMap;
import jakarta.ws.rs.core.MultivaluedMap;
import java.io.IOException;
import java.lang.annotation.Annotation;
import java.lang.reflect.Type;
import java.net.URI;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The filter must attach exactly one {@code Authorization: Bearer ...}
 * header, replacing anything that was there before. Tested against a
 * hand-written {@link ClientRequestContext} stub -- no server, no network.
 */
class BearerTokenFilterTest {

    /** Minimal stub: only the headers map is real. */
    private static final class StubRequestContext implements ClientRequestContext {
        final MultivaluedMap<String, Object> headers = new MultivaluedHashMap<>();

        @Override
        public MultivaluedMap<String, Object> getHeaders() {
            return headers;
        }

        @Override
        public MultivaluedMap<String, String> getStringHeaders() {
            MultivaluedMap<String, String> result = new MultivaluedHashMap<>();
            headers.forEach((name, values) -> values.forEach(
                    value -> result.add(name, String.valueOf(value))));
            return result;
        }

        @Override public Object getProperty(String name) { return null; }
        @Override public void setProperty(String name, Object object) { }
        @Override public void removeProperty(String name) { }
        @Override public java.util.Collection<String> getPropertyNames() { return List.of(); }
        @Override public URI getUri() { return URI.create("https://app.hayai.ch/"); }
        @Override public void setUri(URI uri) { }
        @Override public String getMethod() { return "GET"; }
        @Override public void setMethod(String method) { }
        @Override public Date getDate() { return null; }
        @Override public Locale getLanguage() { return null; }
        @Override public MediaType getMediaType() { return null; }
        @Override public List<MediaType> getAcceptableMediaTypes() { return List.of(); }
        @Override public List<Locale> getAcceptableLanguages() { return List.of(); }
        @Override public Map<String, Cookie> getCookies() { return Map.of(); }
        @Override public String getHeaderString(String name) {
            Object value = headers.getFirst(name);
            return value == null ? null : String.valueOf(value);
        }
        @Override public boolean hasEntity() { return false; }
        @Override public Object getEntity() { return null; }
        @Override public Class<?> getEntityClass() { return null; }
        @Override public Type getEntityType() { return null; }
        @Override public Annotation[] getEntityAnnotations() { return new Annotation[0]; }
        @Override public void setEntity(Object entity) { }
        @Override public void setEntity(Object entity, Annotation[] annotations,
                                        MediaType mediaType) { }
        @Override public java.io.OutputStream getEntityStream() { return null; }
        @Override public void setEntityStream(java.io.OutputStream stream) { }
        @Override public jakarta.ws.rs.client.Client getClient() { return null; }
        @Override public Configuration getConfiguration() { return null; }
        @Override public void abortWith(jakarta.ws.rs.core.Response response) { }
    }

    private static TokenProvider providerReturning(String token) {
        TokenClient client = form -> new TokenResponse(token, "Bearer", 3600, "hayai:detect");
        return new TokenProvider(client, "test-client", "test-service-account",
                "test-app-password", "hayai:detect", java.time.Clock.systemUTC());
    }

    @Test
    void addsBearerAuthorizationHeader() throws IOException {
        StubRequestContext context = new StubRequestContext();

        new BearerTokenFilter(providerReturning("token-abc")).filter(context);

        assertEquals(List.of("Bearer token-abc"),
                context.getHeaders().get(HttpHeaders.AUTHORIZATION));
    }

    @Test
    void replacesExistingAuthorizationHeaderInsteadOfAddingASecondOne()
            throws IOException {
        StubRequestContext context = new StubRequestContext();
        context.getHeaders().add(HttpHeaders.AUTHORIZATION, "Bearer stale-token");

        new BearerTokenFilter(providerReturning("token-fresh")).filter(context);

        assertEquals(List.of("Bearer token-fresh"),
                context.getHeaders().get(HttpHeaders.AUTHORIZATION));
        assertNull(context.getHeaders().getFirst("X-Not-Set"));
    }
}
