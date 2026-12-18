package ch.hayai.example.springboot;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

/**
 * Minimal Spring Boot application that calls the Hayai document API as a
 * machine client. See the README for how authentication works; in short:
 * Spring Security's OAuth2 client support exchanges your service-account
 * username and app password for a short-lived JWT, caches it, and attaches
 * it to every Hayai API call. There is no provider client secret.
 */
@SpringBootApplication
@EnableConfigurationProperties(HayaiProperties.class)
public class HayaiExampleApplication {

    public static void main(String[] args) {
        SpringApplication.run(HayaiExampleApplication.class, args);
    }
}
