package com.checkout.payment.gateway.observability;

import static org.assertj.core.api.Assertions.assertThat;

import com.checkout.payment.gateway.observability.PaymentMetrics.BankResult;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

/**
 * Runs the real server so Actuator gets its own port, as in production. The bank is never called:
 * only Rejected requests are sent.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT,
    properties = "management.server.port=0")
@AutoConfigureObservability(tracing = false)
class ManagementEndpointsTest {

  @LocalServerPort
  private int apiPort;
  @LocalManagementPort
  private int managementPort;
  @Autowired
  private TestRestTemplate http;
  @Autowired
  private PaymentMetrics metrics;

  private String management(String path) {
    return "http://localhost:" + managementPort + path;
  }

  @Test
  void whenGatewayIsRunningThenHealthLivenessAndReadinessAreUp() {
    for (String path : new String[] {"/actuator/health", "/actuator/health/liveness",
        "/actuator/health/readiness"}) {
      ResponseEntity<String> response = http.getForEntity(management(path), String.class);

      assertThat(response.getStatusCode()).as(path).isEqualTo(HttpStatus.OK);
      assertThat(response.getBody()).as(path).contains("\"status\":\"UP\"");
    }
  }

  @Test
  void whenPaymentsAreProcessedThenPrometheusExposesThem() {
    HttpHeaders headers = new HttpHeaders();
    headers.setContentType(MediaType.APPLICATION_JSON);
    http.postForEntity("http://localhost:" + apiPort + "/payments",
        new HttpEntity<>("{\"currency\": \"GBP\"}", headers), String.class);

    String body = http.getForObject(management("/actuator/prometheus"), String.class);

    assertThat(body).contains("payments_processed_total{currency=\"GBP\",outcome=\"rejected\"");
  }

  // Histogram buckets are what let a dashboard compute the bank's p95/p99 latency. Only a real
  // exporter publishes them, so this is checked here rather than with SimpleMeterRegistry.
  @Test
  void whenBankRequestIsRecordedThenPrometheusExposesLatencyBuckets() {
    metrics.bankRequestFinished(metrics.startBankRequest(), BankResult.AUTHORIZED);

    String body = http.getForObject(management("/actuator/prometheus"), String.class);

    assertThat(body).contains("acquiring_bank_requests_seconds_bucket{result=\"authorized\"");
  }

  @Test
  void whenActuatorIsRequestedOnTheApiPortThenItIsNotThere() {
    ResponseEntity<String> response = http.getForEntity(
        "http://localhost:" + apiPort + "/actuator/health", String.class);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
  }
}
