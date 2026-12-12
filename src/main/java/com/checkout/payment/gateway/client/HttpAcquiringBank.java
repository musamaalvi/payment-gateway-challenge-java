package com.checkout.payment.gateway.client;

import com.checkout.payment.gateway.client.BankOutcome.Decided;
import com.checkout.payment.gateway.client.BankOutcome.NoDecision;
import com.checkout.payment.gateway.client.BankOutcome.Reason;
import com.checkout.payment.gateway.model.PaymentRequest;
import com.checkout.payment.gateway.observability.PaymentMetrics;
import com.checkout.payment.gateway.observability.PaymentMetrics.BankResult;
import io.micrometer.core.instrument.Timer;
import java.net.SocketTimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

/**
 * The Acquiring Bank over HTTP. Anything other than an explicit {@code authorized: true/false}
 * is No Decision. Every call is timed and recorded by its result.
 */
@Component
public class HttpAcquiringBank implements AcquiringBank {

  private static final Logger LOG = LoggerFactory.getLogger(HttpAcquiringBank.class);

  private final RestTemplate restTemplate;
  private final PaymentMetrics metrics;

  public HttpAcquiringBank(RestTemplate bankRestTemplate, PaymentMetrics metrics) {
    this.restTemplate = bankRestTemplate;
    this.metrics = metrics;
  }

  @Override
  public BankOutcome authorize(PaymentRequest request) {
    BankPaymentRequest bankRequest = new BankPaymentRequest(
        request.cardNumber(),
        String.format("%02d/%d", request.expiryMonth(), request.expiryYear()),
        request.currency(),
        request.amount(),
        request.cvv());

    Timer.Sample sample = metrics.startBankRequest();
    BankPaymentResponse response;
    try {
      response = restTemplate.postForObject("/payments", bankRequest, BankPaymentResponse.class);
    } catch (HttpClientErrorException e) {
      // The bank rejected what we sent, so our own validation let something through.
      LOG.error("Acquiring bank rejected our request {}: {}", bankRequest, e.getStatusCode());
      return noDecision(sample, BankResult.HTTP_4XX, Reason.ERROR, e);
    } catch (HttpServerErrorException e) {
      return noDecision(sample, BankResult.HTTP_5XX, Reason.ERROR, e);
    } catch (ResourceAccessException e) {
      if (e.getCause() instanceof SocketTimeoutException) {
        return noDecision(sample, BankResult.TIMEOUT, Reason.TIMEOUT, e);
      }
      return noDecision(sample, BankResult.UNREACHABLE, Reason.ERROR, e);
    } catch (RestClientException e) {
      return noDecision(sample, BankResult.UNREADABLE, Reason.ERROR, e);
    }

    if (response == null || response.authorized() == null) {
      LOG.warn("Acquiring bank response had no decision: {}", response);
      metrics.bankRequestFinished(sample, BankResult.UNREADABLE);
      return new NoDecision(Reason.ERROR);
    }
    metrics.bankRequestFinished(sample,
        response.authorized() ? BankResult.AUTHORIZED : BankResult.DECLINED);
    return new Decided(response.authorized(), response.authorizationCode());
  }

  private NoDecision noDecision(Timer.Sample sample, BankResult result, Reason reason,
      RestClientException cause) {
    LOG.warn("Acquiring bank gave no decision ({})", result, cause);
    metrics.bankRequestFinished(sample, result);
    return new NoDecision(reason);
  }
}
