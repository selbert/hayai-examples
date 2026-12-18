package ch.hayai.example;

import jakarta.ws.rs.ApplicationPath;
import jakarta.ws.rs.core.Application;

/**
 * Jakarta REST application root. With the context root {@code /} from
 * {@code server.xml}, the demo endpoints are at {@code /example/...}.
 * No {@code web.xml} is needed on Jakarta EE 10.
 */
@ApplicationPath("/")
public class HayaiApplication extends Application {
}
