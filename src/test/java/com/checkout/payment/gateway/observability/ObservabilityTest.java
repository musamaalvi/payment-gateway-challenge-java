package com.checkout.payment.gateway.observability;

import static com.checkout.payment.gateway.controller.PaymentGatewayController.IDEMPOTENCY_KEY_HEADER;
import static com.checkout.payment.gateway.observability.RequestIdFilter.REQUEST_ID_HEADER;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

/**
 * Checks what each payment outcome records. Meters are shared by every test in this Spring
 * context, so assertions compare counts before and after.
 */
@SpringBootTest(properties = "acquiring-bank.read-timeout=500ms")
@AutoConfigureMockMvc
class ObservabilityTest {

  private static final int EXPIRY_YEAR = YearMonth.now(ZoneOffset.UTC).getYear() + 1;
  private static final String UUID_PATTERN = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-"
      + "[0-9a-f]{12}";

  @RegisterExtension
  static WireMockExtension bank = WireMockExtension.newInstance()
      .options(wireMockConfig().dynamicPort())
      .build();

  @DynamicPropertySource
  static void bankUrl(DynamicPropertyRegistry registry) {
    registry.add("acquiring-bank.base-url", bank::baseUrl);
  }

  @Autowired
  private MockMvc mvc;
  @Autowired
  private MeterRegistry registry;

  private static String paymentJson(String currency) {
    return """
        {
          "card_number": "2222405343248877",
          "expiry_month": 4,
          "expiry_year": %d,
          "currency": "%s",
          "amount": 1050,
          "cvv": "123"
        }
        """.formatted(EXPIRY_YEAR, currency);
  }

  private static MockHttpServletRequestBuilder paymentRequest(String json) {
    return MockMvcRequestBuilders.post("/payments")
        .contentType(MediaType.APPLICATION_JSON)
        .content(json);
  }

  private ResultActions postPayment(String json) throws Exception {
    return mvc.perform(paymentRequest(json));
  }

  private void bankReplies(String json) {
    bank.stubFor(post("/payments").willReturn(okJson(json)));
  }

  private double processed(String outcome, String currency) {
    Counter counter = registry.find(PaymentMetrics.PAYMENTS_PROCESSED)
        .tag("outcome", outcome).tag("currency", currency).counter();
    return counter == null ? 0 : counter.count();
  }

  private double totalProcessed() {
    return registry.find(PaymentMetrics.PAYMENTS_PROCESSED).counters().stream()
        .mapToDouble(Counter::count).sum();
  }

  private long bankRequests(String result) {
    Timer timer = registry.find(PaymentMetrics.BANK_REQUESTS).tag("result", result).timer();
    return timer == null ? 0 : timer.count();
  }

  private double claims(String result) {
    Counter counter = registry.find(PaymentMetrics.IDEMPOTENCY_CLAIMS).tag("result", result)
        .counter();
    return counter == null ? 0 : counter.count();
  }

  @Test
  void whenBankAuthorizesThenOutcomeAndBankCallAreRecorded() throws Exception {
    bankReplies("{\"authorized\": true, \"authorization_code\": \"a\"}");
    double before = processed("authorized", "GBP");
    long bankBefore = bankRequests("authorized");

    postPayment(paymentJson("GBP")).andExpect(status().isCreated());

    assertThat(processed("authorized", "GBP")).isEqualTo(before + 1);
    assertThat(bankRequests("authorized")).isEqualTo(bankBefore + 1);
  }

  @Test
  void whenBankDeclinesThenOutcomeAndBankCallAreRecorded() throws Exception {
    bankReplies("{\"authorized\": false, \"authorization_code\": \"\"}");
    double before = processed("declined", "USD");
    long bankBefore = bankRequests("declined");

    postPayment(paymentJson("USD")).andExpect(status().isCreated());

    assertThat(processed("declined", "USD")).isEqualTo(before + 1);
    assertThat(bankRequests("declined")).isEqualTo(bankBefore + 1);
  }

  @Test
  void whenRequestIsRejectedWithUnsupportedCurrencyThenItIsTaggedInvalid() throws Exception {
    double before = processed("rejected", "invalid");

    postPayment(paymentJson("XYZ")).andExpect(status().isBadRequest());

    assertThat(processed("rejected", "invalid")).isEqualTo(before + 1);
    assertThat(registry.find(PaymentMetrics.PAYMENTS_PROCESSED).tag("currency", "XYZ").counter())
        .isNull();
  }

  @Test
  void whenRequestIsRejectedWithValidCurrencyThenItKeepsThatCurrency() throws Exception {
    double before = processed("rejected", "EUR");

    postPayment(paymentJson("EUR").replace("1050", "0")).andExpect(status().isBadRequest());

    assertThat(processed("rejected", "EUR")).isEqualTo(before + 1);
  }

  @Test
  void whenBodyCannotBeReadThenItIsCountedAsRejected() throws Exception {
    double before = processed("rejected", "invalid");

    postPayment("{not json").andExpect(status().isBadRequest());

    assertThat(processed("rejected", "invalid")).isEqualTo(before + 1);
  }

  @Test
  void whenBankErrorsThenNoDecisionErrorAndHttp5xxAreRecorded() throws Exception {
    bank.stubFor(post("/payments").willReturn(aResponse().withStatus(503)));
    double before = processed("no_decision_error", "GBP");
    long bankBefore = bankRequests("http_5xx");

    postPayment(paymentJson("GBP")).andExpect(status().isBadGateway());

    assertThat(processed("no_decision_error", "GBP")).isEqualTo(before + 1);
    assertThat(bankRequests("http_5xx")).isEqualTo(bankBefore + 1);
  }

  @Test
  void whenBankTimesOutThenNoDecisionTimeoutAndTimeoutAreRecorded() throws Exception {
    bank.stubFor(post("/payments").willReturn(
        okJson("{\"authorized\": true, \"authorization_code\": \"a\"}").withFixedDelay(1000)));
    double before = processed("no_decision_timeout", "GBP");
    long bankBefore = bankRequests("timeout");

    postPayment(paymentJson("GBP")).andExpect(status().isGatewayTimeout());

    assertThat(processed("no_decision_timeout", "GBP")).isEqualTo(before + 1);
    assertThat(bankRequests("timeout")).isEqualTo(bankBefore + 1);
  }

  @Test
  void whenBankResponseHasNoDecisionThenUnreadableIsRecorded() throws Exception {
    bankReplies("{\"authorization_code\": \"a\"}");
    long bankBefore = bankRequests("unreadable");

    postPayment(paymentJson("GBP")).andExpect(status().isBadGateway());

    assertThat(bankRequests("unreadable")).isEqualTo(bankBefore + 1);
  }

  @Test
  void whenPaymentIsReplayedThenItIsNotCountedAsProcessedAgain() throws Exception {
    bankReplies("{\"authorized\": true, \"authorization_code\": \"a\"}");
    String key = UUID.randomUUID().toString();
    double newBefore = claims("new");
    double replayedBefore = claims("replayed");

    mvc.perform(paymentRequest(paymentJson("GBP")).header(IDEMPOTENCY_KEY_HEADER, key))
        .andExpect(status().isCreated());
    double processedAfterFirst = totalProcessed();
    mvc.perform(paymentRequest(paymentJson("GBP")).header(IDEMPOTENCY_KEY_HEADER, key))
        .andExpect(status().isCreated());

    assertThat(totalProcessed()).isEqualTo(processedAfterFirst);
    assertThat(claims("new")).isEqualTo(newBefore + 1);
    assertThat(claims("replayed")).isEqualTo(replayedBefore + 1);
  }

  @Test
  void whenKeyIsReusedForADifferentRequestThenMismatchIsRecorded() throws Exception {
    bankReplies("{\"authorized\": true, \"authorization_code\": \"a\"}");
    String key = UUID.randomUUID().toString();
    double before = claims("mismatch");

    mvc.perform(paymentRequest(paymentJson("GBP")).header(IDEMPOTENCY_KEY_HEADER, key));
    mvc.perform(paymentRequest(paymentJson("USD")).header(IDEMPOTENCY_KEY_HEADER, key))
        .andExpect(status().isUnprocessableEntity());

    assertThat(claims("mismatch")).isEqualTo(before + 1);
  }

  @Test
  void whenRequestIdIsSentThenItIsEchoedBack() throws Exception {
    mvc.perform(MockMvcRequestBuilders.get("/payments/" + UUID.randomUUID())
            .header(REQUEST_ID_HEADER, "merchant-req-42"))
        .andExpect(header().string(REQUEST_ID_HEADER, "merchant-req-42"));
  }

  @Test
  void whenNoRequestIdIsSentThenOneIsGenerated() throws Exception {
    mvc.perform(MockMvcRequestBuilders.get("/payments/" + UUID.randomUUID()))
        .andExpect(header().string(REQUEST_ID_HEADER, matchesPattern(UUID_PATTERN)));
  }

  @Test
  void whenRequestIdIsInvalidThenItIsReplacedAndTheRequestStillSucceeds() throws Exception {
    bankReplies("{\"authorized\": true, \"authorization_code\": \"a\"}");
    String tooLong = "r".repeat(129);

    postPayment(paymentJson("GBP"))
        .andExpect(status().isCreated());
    mvc.perform(paymentRequest(paymentJson("GBP")).header(REQUEST_ID_HEADER, tooLong))
        .andExpect(status().isCreated())
        .andExpect(header().string(REQUEST_ID_HEADER, matchesPattern(UUID_PATTERN)))
        .andExpect(header().string(REQUEST_ID_HEADER, not(tooLong)));
  }

  @Test
  void whenRequestEndsThenLogContextIsCleared() throws Exception {
    bankReplies("{\"authorized\": true, \"authorization_code\": \"a\"}");

    mvc.perform(paymentRequest(paymentJson("GBP"))
            .header(IDEMPOTENCY_KEY_HEADER, UUID.randomUUID().toString()))
        .andExpect(status().isCreated());

    // MockMvc runs the request on this thread, so anything left behind would show up here.
    assertThat(MDC.getCopyOfContextMap()).isNullOrEmpty();
  }
}
