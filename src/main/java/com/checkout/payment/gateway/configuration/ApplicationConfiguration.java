package com.checkout.payment.gateway.configuration;

import com.fasterxml.jackson.databind.cfg.CoercionAction;
import com.fasterxml.jackson.databind.cfg.CoercionInputShape;
import com.fasterxml.jackson.databind.type.LogicalType;
import java.time.Clock;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestTemplate;

@Configuration
@EnableConfigurationProperties(AcquiringBankProperties.class)
public class ApplicationConfiguration {

  @Bean
  public RestTemplate bankRestTemplate(RestTemplateBuilder builder,
      AcquiringBankProperties properties) {
    return builder
        .rootUri(properties.baseUrl())
        .setConnectTimeout(properties.connectTimeout())
        .setReadTimeout(properties.readTimeout())
        .build();
  }

  @Bean
  public Clock clock() {
    return Clock.systemUTC();
  }

  // Every field must arrive as its documented JSON type. String-to-number coercion and
  // float-to-int truncation are switched off in application.properties; this also stops numbers
  // and booleans being turned into strings (e.g. a numeric card_number).
  @Bean
  public Jackson2ObjectMapperBuilderCustomizer strictJsonTypes() {
    return builder -> builder.postConfigurer(mapper -> mapper.coercionConfigFor(LogicalType.Textual)
        .setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
        .setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
        .setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail));
  }
}
