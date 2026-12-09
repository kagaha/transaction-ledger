package com.example.transaction_ledger.integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.transaction_ledger.support.AbstractIntegrationTest;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * INTEGRATION TEST: Actuator health endpoints.
 *
 * Starts the real application on a random port (against the Testcontainers MySQL from the base
 * class) and calls it over real HTTP. Checks that the health endpoints work, and that nothing
 * else from Actuator is exposed.
 *
 * The properties line is repeated here because this annotation replaces the one on the base class.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "DB_PASSWORD=unused")
class ActuatorHealthIntegrationTest extends AbstractIntegrationTest {

    // The port Spring picked for this test run (works without any test-specific imports)
    @Value("${local.server.port}")
    int port;

    private final HttpClient client = HttpClient.newHttpClient();

    private HttpResponse<String> get(String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET().build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void health_isUp_whenDatabaseIsReachable() throws Exception {
        HttpResponse<String> response = get("/actuator/health");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("\"status\":\"UP\"");
    }

    @Test
    void livenessAndReadinessProbes_areAvailable() throws Exception {
        assertThat(get("/actuator/health/liveness").statusCode()).isEqualTo(200);
        assertThat(get("/actuator/health/readiness").statusCode()).isEqualTo(200);
    }

    @Test
    void health_doesNotRevealDetails() throws Exception {
        // No database name, disk space or other internals in the public response
        assertThat(get("/actuator/health").body()).doesNotContain("components").doesNotContain("db");
    }

    @Test
    void otherActuatorEndpoints_areNotExposed() throws Exception {
        assertThat(get("/actuator/env").statusCode()).isEqualTo(404);
        assertThat(get("/actuator/beans").statusCode()).isEqualTo(404);
        assertThat(get("/actuator/heapdump").statusCode()).isEqualTo(404);
    }
}