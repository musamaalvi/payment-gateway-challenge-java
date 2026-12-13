package com.checkout.payment.gateway.controller;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.startsWith;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.model.Payment;
import com.checkout.payment.gateway.repository.PaymentsRepository;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.jayway.jsonpath.JsonPath;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

@SpringBootTest(properties = "acquiring-bank.read-timeout=500ms")
@AutoConfigureMockMvc
class PaymentGatewayControllerTest {

  private static final int EXPIRY_YEAR = YearMonth.now(ZoneOffset.UTC).getYear() + 1;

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
  @SpyBean
  private PaymentsRepository paymentsRepository;

  private static String paymentJson(String cardNumber) {
    return """
        {
          "card_number": "%s",
          "expiry_month": 4,
          "expiry_year": %d,
          "currency": "GBP",
          "amount": 1050,
          "cvv": "123"
        }
        """.formatted(cardNumber, EXPIRY_YEAR);
  }

  private ResultActions postPayment(String json) throws Exception {
    return mvc.perform(MockMvcRequestBuilders.post("/payments")
        .contentType(MediaType.APPLICATION_JSON)
        .content(json));
  }

  private void bankReplies(String json) {
    bank.stubFor(post("/payments").willReturn(okJson(json)));
  }

  @Test
  void whenBankAuthorizesThenPaymentIsCreatedAsAuthorizedAndCanBeRetrieved() throws Exception {
    bankReplies("{\"authorized\": true, \"authorization_code\": \"auth-123\"}");

    String body = postPayment(paymentJson("2222405343248877"))
        .andExpect(status().isCreated())
        .andExpect(header().string("Location", startsWith("/payments/")))
        .andExpect(jsonPath("$.status").value("Authorized"))
        .andExpect(jsonPath("$.card_number_last_four").value("8877"))
        .andExpect(jsonPath("$.expiry_month").value(4))
        .andExpect(jsonPath("$.expiry_year").value(EXPIRY_YEAR))
        .andExpect(jsonPath("$.currency").value("GBP"))
        .andExpect(jsonPath("$.amount").value(1050))
        .andExpect(jsonPath("$.card_number").doesNotExist())
        .andExpect(jsonPath("$.cvv").doesNotExist())
        .andExpect(jsonPath("$.authorization_code").doesNotExist())
        .andReturn().getResponse().getContentAsString();

    String id = JsonPath.read(body, "$.id");
    mvc.perform(get("/payments/" + id))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.id").value(id))
        .andExpect(jsonPath("$.status").value("Authorized"))
        .andExpect(jsonPath("$.card_number_last_four").value("8877"))
        .andExpect(jsonPath("$.amount").value(1050));
  }

  @Test
  void whenBankDeclinesThenPaymentIsCreatedAsDeclinedAndCanBeRetrieved() throws Exception {
    bankReplies("{\"authorized\": false, \"authorization_code\": \"\"}");

    String body = postPayment(paymentJson("2222405343248878"))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.status").value("Declined"))
        .andReturn().getResponse().getContentAsString();

    mvc.perform(get("/payments/" + JsonPath.read(body, "$.id")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("Declined"));
  }

  @Test
  void whenPaymentIsSentThenBankReceivesItInItsFormat() throws Exception {
    bankReplies("{\"authorized\": true, \"authorization_code\": \"auth-123\"}");

    postPayment(paymentJson("2222405343248877")).andExpect(status().isCreated());

    bank.verify(postRequestedFor(urlEqualTo("/payments")).withRequestBody(equalToJson("""
        {
          "card_number": "2222405343248877",
          "expiry_date": "04/%d",
          "currency": "GBP",
          "amount": 1050,
          "cvv": "123"
        }
        """.formatted(EXPIRY_YEAR))));
  }

  @Test
  void whenCardNumberEndsInZerosThenLastFourKeepsThem() throws Exception {
    bankReplies("{\"authorized\": true, \"authorization_code\": \"auth-123\"}");

    postPayment(paymentJson("2222405343240042"))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.card_number_last_four").value("0042"));
  }

  @Test
  void whenRequestIsInvalidThenItIsRejectedWithEveryErrorAndBankIsNotCalled() throws Exception {
    postPayment("""
        {
          "card_number": "1234",
          "expiry_month": 13,
          "expiry_year": %d,
          "currency": "gbp",
          "amount": 0
        }
        """.formatted(EXPIRY_YEAR))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.status").value("Rejected"))
        .andExpect(jsonPath("$.errors[*].field").value(
            contains("card_number", "expiry_month", "currency", "amount",
                "cvv")))
        .andExpect(jsonPath("$.id").doesNotExist());

    bank.verify(0, postRequestedFor(urlEqualTo("/payments")));
    verify(paymentsRepository, never()).add(any(Payment.class));
  }

  @Test
  void whenAFieldHasTheWrongTypeThenOtherInvalidFieldsAreStillReported() throws Exception {
    postPayment("""
        {
          "card_number": "2222405343248878",
          "expiry_month": 12,
          "expiry_year": 2222028,
          "currency": "USD",
          "amount": 1.0,
          "cvv": "12342222"
        }
        """)
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.status").value("Rejected"))
        .andExpect(jsonPath("$.errors[*].field").value(contains("expiry_date", "amount", "cvv")))
        .andExpect(jsonPath("$.errors[1].message").value("has an invalid type or value"));

    bank.verify(0, postRequestedFor(urlEqualTo("/payments")));
  }

  @Test
  void whenBodyIsNotAJsonObjectThenItIsRejected() throws Exception {
    postPayment("[1, 2]")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errors[*].field").value(contains("body")));
  }

  @Test
  void whenBodyIsNotJsonThenItIsRejected() throws Exception {
    postPayment("{not json")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.status").value("Rejected"))
        .andExpect(jsonPath("$.errors[0].field").value("body"));

    bank.verify(0, postRequestedFor(urlEqualTo("/payments")));
  }

  @Test
  void whenCardNumberIsAJsonNumberThenItIsRejected() throws Exception {
    postPayment(paymentJson("2222405343248877").replace("\"2222405343248877\"", "2222405343248877"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errors[0].field").value("card_number"));
  }

  @Test
  void whenExpiryMonthIsAJsonStringThenItIsRejected() throws Exception {
    postPayment(paymentJson("2222405343248877").replace("\"expiry_month\": 4",
        "\"expiry_month\": \"4\""))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errors[0].field").value("expiry_month"));
  }

  @Test
  void whenExpiryMonthHasALeadingZeroThenItIsRejectedNamingTheField() throws Exception {
    postPayment(paymentJson("2222405343248877").replace("\"expiry_month\": 4",
        "\"expiry_month\": 04"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errors[0].field").value("expiry_month"))
        .andExpect(jsonPath("$.errors[0].message")
            .value("must be a number without leading zeros, e.g. 4 not 04"));
  }

  @Test
  void whenAmountHasADecimalPartThenItIsRejected() throws Exception {
    postPayment(paymentJson("2222405343248877").replace("1050", "10.5"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errors[0].field").value("amount"));
  }

  @Test
  void whenAmountIsTooLargeForALongThenItIsRejected() throws Exception {
    postPayment(paymentJson("2222405343248877").replace("1050", "99999999999999999999"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errors[0].field").value("amount"));
  }

  @Test
  void whenRequestHasUnknownFieldsThenTheyAreIgnored() throws Exception {
    bankReplies("{\"authorized\": true, \"authorization_code\": \"auth-123\"}");

    postPayment(paymentJson("2222405343248877").replace("{", "{\"reference\": \"order-1\","))
        .andExpect(status().isCreated());
  }

  @Test
  void whenBankIsUnavailableThenBadGatewayAndNothingIsStored() throws Exception {
    bank.stubFor(post("/payments").willReturn(aResponse().withStatus(503)));

    postPayment(paymentJson("2222405343248870"))
        .andExpect(status().isBadGateway())
        .andExpect(jsonPath("$.message").exists());

    verify(paymentsRepository, never()).add(any(Payment.class));
  }

  @Test
  void whenBankRejectsOurRequestThenBadGatewayAndNothingIsStored() throws Exception {
    bank.stubFor(post("/payments").willReturn(aResponse().withStatus(400)));

    postPayment(paymentJson("2222405343248877")).andExpect(status().isBadGateway());

    verify(paymentsRepository, never()).add(any(Payment.class));
  }

  @Test
  void whenBankTimesOutThenGatewayTimeoutAndNothingIsStored() throws Exception {
    bank.stubFor(post("/payments").willReturn(
        okJson("{\"authorized\": true, \"authorization_code\": \"late\"}").withFixedDelay(2000)));

    postPayment(paymentJson("2222405343248877")).andExpect(status().isGatewayTimeout());

    verify(paymentsRepository, never()).add(any(Payment.class));
  }

  @Test
  void whenBankResponseIsNotJsonThenBadGatewayAndNothingIsStored() throws Exception {
    bank.stubFor(post("/payments").willReturn(aResponse().withStatus(200)
        .withHeader("Content-Type", "application/json").withBody("<html>oops</html>")));

    postPayment(paymentJson("2222405343248877")).andExpect(status().isBadGateway());

    verify(paymentsRepository, never()).add(any(Payment.class));
  }

  @Test
  void whenBankResponseHasNoDecisionThenBadGatewayAndNothingIsStored() throws Exception {
    bankReplies("{\"authorization_code\": \"auth-123\"}");

    postPayment(paymentJson("2222405343248877")).andExpect(status().isBadGateway());

    verify(paymentsRepository, never()).add(any(Payment.class));
  }

  @Test
  void whenPaymentWithIdExistsThenCorrectPaymentIsReturned() throws Exception {
    Payment payment = new Payment(UUID.randomUUID(), PaymentStatus.AUTHORIZED, "4321", 12,
        EXPIRY_YEAR, "USD", 10, "auth-123");
    paymentsRepository.add(payment);

    mvc.perform(get("/payments/" + payment.id()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("Authorized"))
        .andExpect(jsonPath("$.card_number_last_four").value("4321"))
        .andExpect(jsonPath("$.expiry_month").value(12))
        .andExpect(jsonPath("$.expiry_year").value(EXPIRY_YEAR))
        .andExpect(jsonPath("$.currency").value("USD"))
        .andExpect(jsonPath("$.amount").value(10));
  }

  @Test
  void whenPaymentWithIdDoesNotExistThen404IsReturned() throws Exception {
    mvc.perform(get("/payments/" + UUID.randomUUID()))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.message").value("Payment not found"));
  }

  @Test
  void whenPaymentIdIsMalformedThen404IsReturned() throws Exception {
    mvc.perform(get("/payments/not-a-uuid"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.message").value("Payment not found"));
  }
}
