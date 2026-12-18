package ch.hayai.example.jakartaee;

import jakarta.ws.rs.ApplicationPath;
import jakarta.ws.rs.core.Application;

/**
 * Jakarta REST bootstrap. With {@code @ApplicationPath("/")} the resource paths
 * are exactly {@code /example/...} below the WAR's context root - no web.xml
 * needed.
 */
@ApplicationPath("/")
public class HayaiExampleApplication extends Application {
}
