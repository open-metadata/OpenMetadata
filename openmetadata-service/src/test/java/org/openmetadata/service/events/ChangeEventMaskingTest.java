/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.service.events;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import io.collate.generated.CollateEntityWithASecret;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.auth.JWTAuthMechanism;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;
import org.openmetadata.schema.entity.teams.AuthenticationMechanism;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.security.client.OpenMetadataJWTClientConfig;
import org.openmetadata.schema.services.connections.metadata.OpenMetadataConnection;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;

class ChangeEventMaskingTest {

  // put, not putIfAbsent: the map is shared by every test in this JVM, and an entry another test
  // left for the same type must not decide which class these events are masked as.
  @BeforeAll
  static void knowTheEntityTypes() {
    EntityInterface.ENTITY_TYPE_TO_CLASS_MAP.put(Entity.USER, User.class);
    EntityInterface.ENTITY_TYPE_TO_CLASS_MAP.put(Entity.TABLE, Table.class);
    // The map is keyed by the lower-cased entity type.
    EntityInterface.ENTITY_TYPE_TO_CLASS_MAP.put(
        Entity.INGESTION_PIPELINE.toLowerCase(Locale.ROOT), IngestionPipeline.class);
  }

  @Test
  void aCopyKeepsTheDomainsTheRecursiveFlagAndTheIncrementalChangeDescription() {
    final UUID domain = UUID.randomUUID();
    final ChangeDescription incremental = new ChangeDescription().withPreviousVersion(0.1);
    final ChangeEvent original =
        userEvent(bot())
            .withDomains(List.of(domain))
            .withRecursive(true)
            .withIncrementalChangeDescription(incremental);

    final ChangeEvent copy = ChangeEventHandler.copyChangeEvent(original);

    assertEquals(List.of(domain), copy.getDomains());
    assertEquals(true, copy.getRecursive());
    assertEquals(incremental, copy.getIncrementalChangeDescription());
  }

  @Test
  void aBotsTokenLeavesAnEntityHeldAsAnObject() {
    final String stored = ChangeEventMasking.masked(JsonUtils.pojoToJson(userEvent(bot())));

    final JsonNode entity = storedEntity(stored);
    assertFalse(entity.has("authenticationMechanism"));
    assertEquals("ingestion-bot", entity.path("name").asText());
  }

  @Test
  void aBotsTokenLeavesAnEntityHeldAsAString() {
    final String stored =
        ChangeEventMasking.masked(JsonUtils.pojoToJson(userEvent(JsonUtils.pojoToJson(bot()))));

    final JsonNode entity = storedEntity(stored);
    assertFalse(entity.has("authenticationMechanism"));
    assertEquals("ingestion-bot", entity.path("name").asText());
  }

  @Test
  void aPipelinesServerTokenLeavesItsEvent() {
    final IngestionPipeline pipeline =
        new IngestionPipeline()
            .withId(UUID.randomUUID())
            .withName("metadata")
            .withOpenMetadataServerConnection(
                new OpenMetadataConnection()
                    .withHostPort("http://localhost:8585/api")
                    .withSecurityConfig(
                        new OpenMetadataJWTClientConfig().withJwtToken("eyJ.secret.token")));
    final String event =
        JsonUtils.pojoToJson(
            new ChangeEvent()
                .withId(UUID.randomUUID())
                .withEventType(EventType.ENTITY_UPDATED)
                .withEntityType(Entity.INGESTION_PIPELINE)
                .withEntity(pipeline));

    final JsonNode connection =
        storedEntity(ChangeEventMasking.masked(event)).path("openMetadataServerConnection");
    assertFalse(connection.has("securityConfig"));
    assertEquals("http://localhost:8585/api", connection.path("hostPort").asText());
  }

  // Collate's entities live outside org.openmetadata.schema and are stored through the same DAO.
  @Test
  @SuppressWarnings({"unchecked", "rawtypes"})
  void aMaskedFieldLeavesAnEventAboutACollateEntity() {
    ((Map) EntityInterface.ENTITY_TYPE_TO_CLASS_MAP)
        .put("collateentitywithasecret", CollateEntityWithASecret.class);
    final Map<String, Object> entity = Map.of("name", "plugin", "secret", Map.of("token", "t"));
    final ChangeEvent event =
        new ChangeEvent()
            .withId(UUID.randomUUID())
            .withEventType(EventType.ENTITY_UPDATED)
            .withEntityType("collateEntityWithASecret");

    for (final Object held : List.of(entity, JsonUtils.pojoToJson(entity))) {
      final JsonNode stored =
          storedEntity(ChangeEventMasking.masked(JsonUtils.pojoToJson(event.withEntity(held))));

      assertFalse(stored.has("secret"));
      assertEquals("plugin", stored.path("name").asText());
    }
  }

  @Test
  void anEventOfATypeWithNoMaskedFieldIsStoredAsItCame() {
    final String event =
        JsonUtils.pojoToJson(
            new ChangeEvent()
                .withId(UUID.randomUUID())
                .withEventType(EventType.ENTITY_CREATED)
                .withEntityType(Entity.TABLE)
                .withEntity(Map.of("name", "orders")));

    assertSame(event, ChangeEventMasking.masked(event));
  }

  private static ChangeEvent userEvent(final Object entity) {
    return new ChangeEvent()
        .withId(UUID.randomUUID())
        .withEventType(EventType.ENTITY_UPDATED)
        .withEntityType(Entity.USER)
        .withTimestamp(System.currentTimeMillis())
        .withEntity(entity);
  }

  private static User bot() {
    return new User()
        .withId(UUID.randomUUID())
        .withName("ingestion-bot")
        .withEmail("ingestion-bot@open-metadata.org")
        .withIsBot(true)
        .withAuthenticationMechanism(
            new AuthenticationMechanism()
                .withAuthType(AuthenticationMechanism.AuthType.JWT)
                .withConfig(new JWTAuthMechanism().withJWTToken("eyJ.secret.token")));
  }

  // A masked event holds its entity as a JSON string; one left as an object was never masked.
  private static JsonNode storedEntity(final String storedEvent) {
    final JsonNode entity = JsonUtils.readTree(storedEvent).path("entity");
    assertTrue(entity.isTextual(), "The event was stored without masking its entity");
    return JsonUtils.readTree(entity.asText());
  }
}
