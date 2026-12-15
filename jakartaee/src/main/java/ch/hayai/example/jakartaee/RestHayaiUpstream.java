package ch.hayai.example.jakartaee;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.ClientBuilder;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.client.Invocation;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import java.util.Objects;

/**
 * The production {@link HayaiUpstream}: a Jakarta REST client call to the Hayai
 * API with the bearer token attached. The response entity is read as raw bytes
 * whatever the status, so error bodies (e.g. 422 diagnostics) survive intact.
 */
@ApplicationScoped
public class RestHayaiUpstream implements HayaiUpstream {

    private final HayaiConfig config;

    @Inject
    public RestHayaiUpstream(HayaiConfig config) {
        this.config = Objects.requireNonNull(config, "config");
    }

    @Override
    public UpstreamResponse send(String method, String pathAndQuery, String bearerToken,
                                 byte[] body, String contentType) {
        // Fresh client per call, as in RestTokenFetcher: simple and correct for
        // an example. A busy production client would reuse one Client instance.
        try (Client client = ClientBuilder.newClient()) {
            Invocation.Builder request = client.target(config.apiUrl() + pathAndQuery)
                    .request(MediaType.WILDCARD_TYPE)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + bearerToken);
            Entity<byte[]> entity = body == null ? null
                    : Entity.entity(body, contentType != null
                            ? contentType : MediaType.APPLICATION_OCTET_STREAM);
            try (Response response = entity == null
                    ? request.method(method)
                    : request.method(method, entity)) {
                byte[] responseBody = response.hasEntity()
                        ? response.readEntity(byte[].class)
                        : new byte[0];
                MediaType mediaType = response.getMediaType();
                return new UpstreamResponse(
                        response.getStatus(),
                        mediaType != null ? mediaType.toString() : null,
                        responseBody != null ? responseBody : new byte[0]);
            }
        }
    }
}
