package ch.hayai.example.springboot;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Small demo endpoints that proxy to Hayai through
 * {@link HayaiDocumentClient}, so you can try the authenticated
 * integration with curl:
 *
 * <pre>
 * curl http://localhost:8080/example/formats
 * curl -X POST --data-binary @invoice.xml http://localhost:8080/example/detect
 * curl -X POST --data-binary @invoice.xml \
 *   'http://localhost:8080/example/convert?targetFormat=UBL_2_1'
 * </pre>
 *
 * <p>Hayai's status code, body and content type are passed back unchanged,
 * including {@code 422} validation diagnostics. This controller
 * intentionally has no authentication of its own -- it is a local example,
 * not a service to deploy as-is. The Hayai calls it makes are authenticated
 * with your service-account JWT.
 */
@RestController
@RequestMapping("/example")
public class ExampleController {

    private final HayaiDocumentClient hayai;

    public ExampleController(HayaiDocumentClient hayai) {
        this.hayai = hayai;
    }

    @GetMapping("/formats")
    public ResponseEntity<byte[]> formats() {
        return hayai.formats();
    }

    @PostMapping("/detect")
    public ResponseEntity<byte[]> detect(
            @RequestBody byte[] document,
            @RequestHeader(value = "Content-Type", required = false) MediaType contentType) {
        return hayai.detect(document, contentType);
    }

    @PostMapping("/convert")
    public ResponseEntity<byte[]> convert(
            @RequestParam String targetFormat,
            @RequestBody byte[] document,
            @RequestHeader(value = "Content-Type", required = false) MediaType contentType) {
        return hayai.convert(targetFormat, document, contentType);
    }
}
