package com.checkout.payment.gateway.configuration;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("acquiring-bank")
public record AcquiringBankProperties(String baseUrl, Duration connectTimeout,
                                      Duration readTimeout) {
}
