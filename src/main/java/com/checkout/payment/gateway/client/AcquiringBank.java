package com.checkout.payment.gateway.client;

import com.checkout.payment.gateway.model.PaymentRequest;

/**
 * The Acquiring Bank, as the payment flow sees it: asked to decide on a valid Payment Request, it
 * returns either a decision or No Decision. It never throws for a bank failure.
 */
public interface AcquiringBank {

  BankOutcome authorize(PaymentRequest request);
}
