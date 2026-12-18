package ch.hayai.example;

import io.quarkus.oidc.client.filter.OidcClientFilter;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.rest.client.inject.RegisterRestClient;

/**
 * Typed REST client for the Hayai document API.
 *
 * <p>{@link OidcClientFilter} is the whole authentication integration:
 * Quarkus' OIDC client extension acquires a JWT from the identity
 * provider (client-credentials grant with the service-account username
 * and app password, see {@code application.properties}), caches it until
 * shortly before expiry, and this filter attaches it as
 * {@code Authorization: Bearer <jwt>} to every request made through this
 * client. No token handling code, no client secret.
 *
 * <p>Methods return the raw {@link Response} so Hayai's status codes,
 * error codes and diagnostics reach the caller unchanged -- a {@code 422}
 * with conversion diagnostics is information your integration must not
 * flatten into a generic exception. In a real integration you would map
 * the success bodies to your own DTOs and branch on the status first.
 */
@RegisterRestClient(configKey = "hayai-api")
@OidcClientFilter
@Path("/api/v1/documents")
public interface HayaiClient {

    /** Lists the document formats Hayai can detect, parse and convert. */
    @GET
    @Path("/formats")
    Response formats();

    /**
     * Detects the format and document type of a raw document payload.
     * Requires the {@code hayai:detect} scope.
     */
    @POST
    @Path("/detect")
    @Consumes(MediaType.WILDCARD)
    Response detect(byte[] document);

    /**
     * Converts a raw document to {@code targetFormat} (a versioned format
     * id such as {@code UBL_2_1} or {@code CANONICAL_JSON_V1}; see
     * {@link #formats()}). Requires the {@code hayai:convert} scope.
     *
     * <p>Validation is strict by default: an invalid document or a
     * conversion that would lose information is refused with {@code 422}
     * and explicit diagnostics instead of being silently degraded.
     */
    @POST
    @Path("/convert")
    @Consumes(MediaType.WILDCARD)
    Response convert(@QueryParam("targetFormat") String targetFormat, byte[] document);
}
