package com.checkout.payment.gateway.client;

import com.checkout.payment.gateway.exception.AcquiringBankException;
import com.checkout.payment.gateway.exception.AcquiringBankTimeoutException;
import com.checkout.payment.gateway.model.PaymentRequest;
import java.net.SocketTimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

/**
 * Asks the Acquiring Bank to decide on a payment. Either returns a decision or throws: anything
 * other than an explicit {@code authorized: true/false} counts as no decision.
 */
@Component
public class AcquiringBankClient {

  private static final Logger LOG = LoggerFactory.getLogger(AcquiringBankClient.class);

  private final RestTemplate restTemplate;

  public AcquiringBankClient(RestTemplate bankRestTemplate) {
    this.restTemplate = bankRestTemplate;
  }

  public BankDecision authorize(PaymentRequest request) {
    BankPaymentRequest bankRequest = new BankPaymentRequest(
        request.cardNumber(),
        String.format("%02d/%d", request.expiryMonth(), request.expiryYear()),
        request.currency(),
        request.amount(),
        request.cvv());

    BankPaymentResponse response;
    try {
      response = restTemplate.postForObject("/payments", bankRequest, BankPaymentResponse.class);
    } catch (HttpClientErrorException e) {
      // The bank rejected what we sent, so our own validation let something through.
      LOG.error("Acquiring bank rejected our request {}: {}", bankRequest, e.getStatusCode());
      throw new AcquiringBankException("Acquiring bank rejected the request", e);
    } catch (ResourceAccessException e) {
      if (e.getCause() instanceof SocketTimeoutException) {
        throw new AcquiringBankTimeoutException("Acquiring bank timed out", e);
      }
      throw new AcquiringBankException("Acquiring bank unreachable", e);
    } catch (RestClientException e) {
      throw new AcquiringBankException("Acquiring bank call failed", e);
    }

    if (response == null || response.authorized() == null) {
      throw new AcquiringBankException("Acquiring bank response had no decision: " + response);
    }
    return new BankDecision(response.authorized(), response.authorizationCode());
  }
}
