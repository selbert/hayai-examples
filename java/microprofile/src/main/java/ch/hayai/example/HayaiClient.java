package ch.hayai.example;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.rest.client.annotation.RegisterProvider;
import org.eclipse.microprofile.rest.client.inject.RegisterRestClient;

/**
 * Typed MicroProfile Rest Client for the Hayai document API.
 *
 * <p>The base URL comes from MicroProfile Config
 * ({@code hayai-api/mp-rest/url}, mapped from the {@code HAYAI_API_URL}
 * environment variable in {@code META-INF/microprofile-config.properties}).
 *
 * <p>{@link BearerTokenFilter} is registered on this client only -- not on
 * {@link TokenClient} -- so every Hayai API request carries
 * {@code Authorization: Bearer <jwt>}, where the JWT is acquired and cached
 * by {@link TokenProvider}. MicroProfile has no OIDC client specification
 * (MicroProfile JWT Authentication is about <em>verifying</em> incoming
 * tokens on the server side, not acquiring outgoing ones), so that small
 * provider-plus-filter pair is the authentication integration; everything
 * else here is plain MicroProfile/Jakarta EE.
 *
 * <p>Methods return the raw {@link Response} so Hayai's status codes,
 * error codes and diagnostics reach the caller unchanged -- a {@code 422}
 * with conversion diagnostics is information your integration must not
 * flatten into a generic exception. In a real integration you would map
 * the success bodies to your own DTOs and branch on the status first.
 */
@RegisterRestClient(configKey = "hayai-api")
@RegisterProvider(BearerTokenFilter.class)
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
     * id such as {@code UBL_2_1}; see {@link #formats()}). Requires the
     * {@code hayai:convert} scope.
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
