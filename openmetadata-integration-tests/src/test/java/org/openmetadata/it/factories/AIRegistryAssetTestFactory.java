package org.openmetadata.it.factories;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;

public final class AIRegistryAssetTestFactory {
  private AIRegistryAssetTestFactory() {}

  public static Map<String, Object> createRequest(String type, String name, TestNamespace ns) {
    Map<String, Object> request = new HashMap<>();
    request.put("name", name);
    switch (type) {
      case Entity.AI_APPLICATION -> request.put("applicationType", "Chatbot");
      case Entity.PROMPT_TEMPLATE -> request.put("templateContent", "Describe this asset.");
      case Entity.AI_SKILL -> request.put("instructions", "Review the documentation.");
      case Entity.LLM_MODEL -> {
        request.put("baseModel", "example-model");
        request.put(
            "service",
            ns.trackRoot(Entity.LLM_SERVICE, LLMServiceTestFactory.createOpenAI(ns))
                .getFullyQualifiedName());
      }
      case Entity.MCP_SERVER -> {
        JsonNode service =
            SdkClients.adminClient()
                .getHttpClient()
                .execute(
                    HttpMethod.POST,
                    "/v1/services/mcpServices",
                    Map.of("name", ns.shortPrefix("service"), "serviceType", "Mcp"),
                    JsonNode.class);
        ns.trackRoot(Entity.MCP_SERVICE, UUID.fromString(service.path("id").asText()));
        request.put("service", service.path("fullyQualifiedName").asText());
        request.put("serverType", "DataAccess");
      }
      default -> throw new IllegalArgumentException(type);
    }
    return request;
  }
}
