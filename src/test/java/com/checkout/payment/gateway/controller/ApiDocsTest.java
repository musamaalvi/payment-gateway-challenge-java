package com.checkout.payment.gateway.controller;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

/**
 * POST /payments returns ResponseEntity<?>, so its response schemas come only from annotations.
 * This keeps Swagger describing every outcome.
 */
@SpringBootTest
@AutoConfigureMockMvc
class ApiDocsTest {

  private static final String POST_RESPONSES = "$.paths['/payments'].post.responses";

  @Autowired
  private MockMvc mvc;

  @Test
  void whenApiDocsAreRequestedThenEveryPaymentOutcomeIsDescribed() throws Exception {
    mvc.perform(get("/v3/api-docs"))
        .andExpect(status().isOk())
        .andExpect(jsonPath(POST_RESPONSES + "['201'].content['*/*'].schema.$ref")
            .value("#/components/schemas/PaymentResponse"))
        .andExpect(jsonPath(POST_RESPONSES + "['400'].content['*/*'].schema.$ref")
            .value("#/components/schemas/RejectedResponse"))
        .andExpect(jsonPath(POST_RESPONSES + "['409']").exists())
        .andExpect(jsonPath(POST_RESPONSES + "['422']").exists())
        .andExpect(jsonPath(POST_RESPONSES + "['502']").exists())
        .andExpect(jsonPath(POST_RESPONSES + "['504']").exists());
  }

  // The body is read as raw JSON so every error can be reported, so its schema is annotated.
  @Test
  void whenApiDocsAreRequestedThenThePaymentRequestSchemaIsDescribed() throws Exception {
    mvc.perform(get("/v3/api-docs"))
        .andExpect(status().isOk())
        .andExpect(jsonPath(
            "$.paths['/payments'].post.requestBody.content['application/json'].schema.$ref")
            .value("#/components/schemas/PaymentRequest"));
  }
}
