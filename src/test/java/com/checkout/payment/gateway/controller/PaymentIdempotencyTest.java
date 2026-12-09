package com.checkout.payment.gateway.controller;

import static com.checkout.payment.gateway.controller.PaymentGatewayController.IDEMPOTENCY_KEY_HEADER;
import static com.checkout.payment.gateway.controller.PaymentGatewayController.IDEMPOTENT_REPLAYED_HEADER;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.jayway.jsonpath.JsonPath;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

@SpringBootTest(properties = "acquiring-bank.read-timeout=500ms")
@AutoConfigureMockMvc
class PaymentIdempotencyTest {

  private static final int EXPIRY_YEAR = YearMonth.now(ZoneOffset.UTC).getYear() + 1;
  private static final String AUTHORIZED = "{\"authorized\": true, \"authorization_code\": \"a\"}";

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

  // Every test uses its own key: the store is shared by all tests in this Spring context.
  private final String key = UUID.randomUUID().toString();

  private static String paymentJson(String cardNumber, long amount) {
    return """
        {
          "card_number": "%s",
          "expiry_month": 4,
          "expiry_year": %d,
          "currency": "GBP",
          "amount": %d,
          "cvv": "123"
        }
        """.formatted(cardNumber, EXPIRY_YEAR, amount);
  }

  private static String paymentJson() {
    return paymentJson("2222405343248877", 1050);
  }

  private static MockHttpServletRequestBuilder paymentRequest(String json, String key) {
    MockHttpServletRequestBuilder request = MockMvcRequestBuilders.post("/payments")
        .contentType(MediaType.APPLICATION_JSON)
        .content(json);
    return key == null ? request : request.header(IDEMPOTENCY_KEY_HEADER, key);
  }

  private ResultActions postPayment(String json, String key) throws Exception {
    return mvc.perform(paymentRequest(json, key));
  }

  private static String idOf(ResultActions result) throws Exception {
    return JsonPath.read(result.andReturn().getResponse().getContentAsString(), "$.id");
  }

  private void bankReplies(String json) {
    bank.stubFor(post("/payments").willReturn(okJson(json)));
  }

  private void assertBankCalledTimes(int times) {
    bank.verify(times, postRequestedFor(urlEqualTo("/payments")));
  }

  @Test
  void whenSameRequestIsSentTwiceWithSameKeyThenItIsReplayedAndBankIsCalledOnce()
      throws Exception {
    bankReplies(AUTHORIZED);

    ResultActions first = postPayment(paymentJson(), key)
        .andExpect(status().isCreated())
        .andExpect(header().doesNotExist(IDEMPOTENT_REPLAYED_HEADER));
    String id = idOf(first);

    postPayment(paymentJson(), key)
        .andExpect(status().isCreated())
        .andExpect(header().string(IDEMPOTENT_REPLAYED_HEADER, "true"))
        .andExpect(header().string("Location", "/payments/" + id))
        .andExpect(jsonPath("$.id").value(id))
        .andExpect(jsonPath("$.status").value("Authorized"))
        .andExpect(jsonPath("$.card_number_last_four").value("8877"))
        .andExpect(jsonPath("$.amount").value(1050));

    assertBankCalledTimes(1);
  }

  @Test
  void whenDeclinedRequestIsRetriedWithSameKeyThenDeclinedIsReplayed() throws Exception {
    bankReplies("{\"authorized\": false, \"authorization_code\": \"\"}");

    String id = idOf(postPayment(paymentJson("2222405343248878", 1050), key)
        .andExpect(jsonPath("$.status").value("Declined")));

    postPayment(paymentJson("2222405343248878", 1050), key)
        .andExpect(status().isCreated())
        .andExpect(header().string(IDEMPOTENT_REPLAYED_HEADER, "true"))
        .andExpect(jsonPath("$.id").value(id))
        .andExpect(jsonPath("$.status").value("Declined"));

    assertBankCalledTimes(1);
  }

  @Test
  void whenRetryDiffersOnlyInJsonLayoutThenItIsReplayed() throws Exception {
    bankReplies(AUTHORIZED);
    String id = idOf(postPayment(paymentJson(), key));

    String reorderedAndCompact = """
        {"cvv":"123","amount":1050,"currency":"GBP","expiry_year":%d,"expiry_month":4,\
        "card_number":"2222405343248877"}""".formatted(EXPIRY_YEAR);

    postPayment(reorderedAndCompact, key)
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.id").value(id));

    assertBankCalledTimes(1);
  }

  @Test
  void whenKeyIsReusedForADifferentRequestThen422AndBankIsNotCalledAgain() throws Exception {
    bankReplies(AUTHORIZED);
    postPayment(paymentJson("2222405343248877", 1050), key).andExpect(status().isCreated());

    postPayment(paymentJson("2222405343248877", 9900), key)
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.message").value(
            "This Idempotency-Key was already used for a different request"));

    assertBankCalledTimes(1);
  }

  @Test
  void whenBankFailedThenRetryWithSameKeyReachesBankAgain() throws Exception {
    bank.stubFor(post("/payments").willReturn(aResponse().withStatus(503)));
    postPayment(paymentJson(), key).andExpect(status().isBadGateway());

    bankReplies(AUTHORIZED);
    postPayment(paymentJson(), key)
        .andExpect(status().isCreated())
        .andExpect(header().doesNotExist(IDEMPOTENT_REPLAYED_HEADER))
        .andExpect(jsonPath("$.status").value("Authorized"));

    assertBankCalledTimes(2);
  }

  @Test
  void whenBankTimedOutThenRetryWithSameKeyReachesBankAgain() throws Exception {
    bank.stubFor(post("/payments").willReturn(okJson(AUTHORIZED).withFixedDelay(1000)));
    postPayment(paymentJson(), key).andExpect(status().isGatewayTimeout());

    bankReplies(AUTHORIZED);
    postPayment(paymentJson(), key).andExpect(status().isCreated());

    assertBankCalledTimes(2);
  }

  @Test
  void whenRequestWasRejectedThenCorrectedRequestWithSameKeySucceeds() throws Exception {
    bankReplies(AUTHORIZED);
    postPayment(paymentJson("2222405343248877", 0), key).andExpect(status().isBadRequest());

    postPayment(paymentJson("2222405343248877", 1050), key)
        .andExpect(status().isCreated())
        .andExpect(header().doesNotExist(IDEMPOTENT_REPLAYED_HEADER));

    assertBankCalledTimes(1);
  }

  @Test
  void whenKeyAndBodyAreBothInvalidThenBothAreReported() throws Exception {
    postPayment(paymentJson("2222405343248877", 0), "k".repeat(256))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.status").value("Rejected"))
        .andExpect(jsonPath("$.errors[*].field").value(contains("amount", "Idempotency-Key")));

    assertBankCalledTimes(0);
  }

  @Test
  void whenNoKeyIsSentThenEachRequestCreatesANewPayment() throws Exception {
    bankReplies(AUTHORIZED);

    String first = idOf(postPayment(paymentJson(), null).andExpect(status().isCreated()));
    String second = idOf(postPayment(paymentJson(), null)
        .andExpect(status().isCreated())
        .andExpect(header().doesNotExist(IDEMPOTENT_REPLAYED_HEADER)));

    assertThat(second).isNotEqualTo(first);
    assertBankCalledTimes(2);
  }

  @Test
  void whenSameKeyArrivesWhileFirstRequestIsInProgressThenSecondGets409() throws Exception {
    // The bank is slow enough that both requests overlap, but within the 500ms read timeout.
    bank.stubFor(post("/payments").willReturn(okJson(AUTHORIZED).withFixedDelay(300)));

    CountDownLatch start = new CountDownLatch(1);
    Callable<MockHttpServletResponse> send = () -> {
      start.await();
      return mvc.perform(paymentRequest(paymentJson(), key)).andReturn().getResponse();
    };

    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      Future<MockHttpServletResponse> a = executor.submit(send);
      Future<MockHttpServletResponse> b = executor.submit(send);
      start.countDown();

      List<Integer> statuses = List.of(a.get().getStatus(), b.get().getStatus());
      assertThat(statuses).containsExactlyInAnyOrder(201, 409);
    } finally {
      executor.shutdown();
    }

    assertBankCalledTimes(1);
  }
}
