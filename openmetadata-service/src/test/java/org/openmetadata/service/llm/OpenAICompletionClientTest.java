/*
 * Copyright 2024 Collate.
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * http://www.apache.org/licenses/LICENSE-2.0
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.openmetadata.service.llm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.schema.configuration.LLMConfiguration;
import org.openmetadata.schema.configuration.LLMOpenAIConfig;

class OpenAICompletionClientTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private static final String RESPONSE =
      "{\"choices\":[{\"message\":{\"content\":\"hello\"}}],"
          + "\"usage\":{\"prompt_tokens\":11,\"completion_tokens\":7,\"total_tokens\":18}}";

  @Test
  void parsesTextAndUsage() {
    CompletionResult result = OpenAICompletionClient.parseResult(RESPONSE);
    assertEquals("hello", result.text());
    assertEquals(11, result.inputTokens());
    assertEquals(7, result.outputTokens());
  }

  @Test
  void requestBodyHonorsOverrides() {
    String body =
        OpenAICompletionClient.buildRequestBody("sys", "user", "override-model", 256, 0.3);
    assertTrue(body.contains("\"model\":\"override-model\""));
    assertTrue(body.contains("\"max_tokens\":256"));
    assertTrue(body.contains("\"temperature\":0.3"));
  }

  @Test
  void requestBodyOmitsTemperatureForModelThatRejectsIt() throws Exception {
    JsonNode body =
        MAPPER.readTree(
            OpenAICompletionClient.buildRequestBody("sys", "user", "o3-mini", 256, 0.0));
    assertFalse(body.has("temperature"));
    assertFalse(body.has("max_tokens"));
    assertEquals(256, body.get("max_completion_tokens").asInt());
  }

  @Test
  void requestBodyKeepsTemperatureForModelThatAcceptsIt() throws Exception {
    JsonNode body =
        MAPPER.readTree(
            OpenAICompletionClient.buildRequestBody("sys", "user", "gpt-4o-mini", 256, 0.0));
    assertEquals(0.0, body.get("temperature").asDouble(-1.0));
    assertEquals(256, body.get("max_tokens").asInt());
    assertFalse(body.has("max_completion_tokens"));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "o1",
        "o1-mini",
        "o3",
        "o3-mini",
        "o4-mini",
        "gpt-5",
        "gpt-5-mini",
        "gpt-5-nano",
        "gpt-5.6",
        "gpt-6"
      })
  void requestBodySendsMaxCompletionTokensForOSeriesAndGpt5Plus(String model) throws Exception {
    JsonNode body =
        MAPPER.readTree(OpenAICompletionClient.buildRequestBody("sys", "user", model, 512, 0.2));
    assertEquals(512, body.get("max_completion_tokens").asInt());
    assertFalse(body.has("max_tokens"));
    assertFalse(body.has("temperature"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"gpt-4o", "gpt-4o-mini", "gpt-4.1", "gpt-4-turbo", "gpt-3.5-turbo"})
  void requestBodySendsMaxTokensForLegacyModels(String model) throws Exception {
    JsonNode body =
        MAPPER.readTree(OpenAICompletionClient.buildRequestBody("sys", "user", model, 512, 0.2));
    assertEquals(512, body.get("max_tokens").asInt());
    assertFalse(body.has("max_completion_tokens"));
    assertEquals(0.2, body.get("temperature").asDouble(-1.0));
  }

  @Test
  void completeSendsMaxCompletionTokensAndOmitsTemperatureOverHttpForGpt5Mini() throws Exception {
    AtomicReference<String> capturedBody = new AtomicReference<>();
    HttpServer server = startCompletionServer(capturedBody);
    try {
      String endpoint = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
      CompletionResult result =
          new OpenAICompletionClient(openAiConfig("gpt-5-mini", 300, endpoint))
              .complete("sys", "user");
      assertEquals("hello", result.text());
      JsonNode sent = MAPPER.readTree(capturedBody.get());
      assertEquals("gpt-5-mini", sent.get("model").asText());
      assertEquals(300, sent.get("max_completion_tokens").asInt());
      assertFalse(sent.has("max_tokens"));
      assertFalse(sent.has("temperature"));
    } finally {
      server.stop(0);
    }
  }

  @Test
  void completeSendsMaxCompletionTokensOverHttpForGpt5AndMaxTokensForGpt4o() throws Exception {
    AtomicReference<String> capturedBody = new AtomicReference<>();
    HttpServer server = startCompletionServer(capturedBody);
    try {
      String endpoint = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";

      CompletionResult gpt5Result =
          new OpenAICompletionClient(openAiConfig("gpt-5.6", 300, endpoint))
              .complete("sys", "user");
      assertEquals("hello", gpt5Result.text());
      JsonNode gpt5Sent = MAPPER.readTree(capturedBody.get());
      assertEquals(300, gpt5Sent.get("max_completion_tokens").asInt());
      assertFalse(gpt5Sent.has("max_tokens"));
      assertFalse(gpt5Sent.has("temperature"));

      CompletionResult gpt4oResult =
          new OpenAICompletionClient(openAiConfig("gpt-4o-mini", 300, endpoint))
              .complete("sys", "user");
      assertEquals("hello", gpt4oResult.text());
      JsonNode gpt4oSent = MAPPER.readTree(capturedBody.get());
      assertEquals(300, gpt4oSent.get("max_tokens").asInt());
      assertFalse(gpt4oSent.has("max_completion_tokens"));
      assertEquals(0.0, gpt4oSent.get("temperature").asDouble(-1.0));
    } finally {
      server.stop(0);
    }
  }

  private static HttpServer startCompletionServer(AtomicReference<String> capturedBody)
      throws Exception {
    HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
    server.createContext(
        "/v1/chat/completions",
        exchange -> {
          String requestBody =
              new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
          capturedBody.set(requestBody);
          String errorMessage = validateRequest(MAPPER.readTree(requestBody));
          int status = errorMessage == null ? 200 : 400;
          String responseBody =
              errorMessage == null
                  ? RESPONSE
                  : "{\"error\":{\"message\":\"" + errorMessage + "\"}}";
          byte[] responseBytes = responseBody.getBytes(StandardCharsets.UTF_8);
          exchange.getResponseHeaders().add("Content-Type", "application/json");
          exchange.sendResponseHeaders(status, responseBytes.length);
          exchange.getResponseBody().write(responseBytes);
          exchange.close();
        });
    server.start();
    return server;
  }

  private static String validateRequest(JsonNode parsed) {
    String model = parsed.path("model").asText();
    boolean isGpt5OrO3 = model.startsWith("gpt-5") || model.startsWith("o3");
    String error = null;
    if (isGpt5OrO3 && parsed.has("max_tokens")) {
      error =
          "Unsupported parameter: 'max_tokens' is not supported with this model. Use 'max_completion_tokens' instead.";
    } else if (isGpt5OrO3 && parsed.has("temperature")) {
      error =
          "Unsupported value: 'temperature' does not support this value with this model. Only the default (1) value is supported.";
    }
    return error;
  }

  private static LLMConfiguration openAiConfig(String modelId, int maxTokens, String endpoint) {
    return new LLMConfiguration()
        .withOpenai(
            new LLMOpenAIConfig()
                .withApiKey("test-key")
                .withModelId(modelId)
                .withMaxTokens(maxTokens)
                .withEndpoint(endpoint));
  }
}
