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
package org.openmetadata.service.jdbi3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.app.App;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineType;
import org.openmetadata.schema.metadataIngestion.ApplicationPipeline;
import org.openmetadata.schema.metadataIngestion.SourceConfig;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.events.ChangeEventHandler;
import org.openmetadata.service.fernet.Fernet;
import org.openmetadata.service.resources.apps.PasswordTestApp;

/**
 * A change event records an ingestion pipeline or an app the same way whether a request made the
 * write (the response filter, or a write outside a request) or an asynchronous or bulk write did.
 */
class ChangeEventCopyTest {
  private static final String TEST_FERNET_KEY = "GhtAEzEb5WD6bTLvwa24JA6ePHxfVLDjb8X4hMShmVY=";
  private static final String APP_SECRET = "app-private-token";

  private CollectionDAO previousDao;
  private final Map<String, EntityRepository<?>> previousRepositories = new HashMap<>();

  @BeforeEach
  void setUp() {
    Fernet.getInstance().setFernetKey(TEST_FERNET_KEY);
    previousDao = Entity.getCollectionDAO();
    for (String type : new String[] {Entity.INGESTION_PIPELINE, Entity.APPLICATION}) {
      if (Entity.hasEntityRepository(type)) {
        previousRepositories.put(type, Entity.getEntityRepository(type));
      }
    }
    Entity.setCollectionDAO(mock(CollectionDAO.class, RETURNS_DEEP_STUBS));
  }

  @AfterEach
  @SuppressWarnings("unchecked")
  void tearDown() {
    Entity.setCollectionDAO(previousDao);
    if (previousRepositories.containsKey(Entity.INGESTION_PIPELINE)) {
      Entity.registerEntity(
          IngestionPipeline.class,
          Entity.INGESTION_PIPELINE,
          (EntityRepository<IngestionPipeline>)
              previousRepositories.get(Entity.INGESTION_PIPELINE));
    }
    if (previousRepositories.containsKey(Entity.APPLICATION)) {
      Entity.registerEntity(
          App.class,
          Entity.APPLICATION,
          (EntityRepository<App>) previousRepositories.get(Entity.APPLICATION));
    }
    Fernet.getInstance().setFernetKey((String) null);
  }

  @Test
  void anApplicationPipelineIsRecordedTheSameWayOnEveryPath() {
    IngestionPipelineRepository repository = new IngestionPipelineRepository(null);
    IngestionPipeline pipeline =
        new IngestionPipeline()
            .withId(UUID.randomUUID())
            .withName("exporter")
            .withFullyQualifiedName("svc.exporter")
            .withPipelineType(PipelineType.APPLICATION)
            .withSourceConfig(
                new SourceConfig()
                    .withConfig(
                        new ApplicationPipeline()
                            .withSourcePythonClass("exporter.App")
                            .withAppPrivateConfig(Map.of("token", APP_SECRET))));

    JsonNode recorded = assertSameOnEveryPath(repository, pipeline);

    assertFalse(recorded.toString().contains(APP_SECRET), recorded.toString());
    assertEquals("exporter.App", recorded.at("/sourceConfig/config/sourcePythonClass").asText());
  }

  @Test
  void anAppIsRecordedTheSameWayOnEveryPath() {
    AppRepository repository = new AppRepository();
    String secret = Fernet.getInstance().encrypt("secret");
    App app =
        new App()
            .withId(UUID.randomUUID())
            .withName("passwordApp")
            .withFullyQualifiedName("passwordApp")
            .withClassName(PasswordTestApp.class.getName())
            .withAppConfiguration(Map.of("host", "db", "password", secret));

    JsonNode recorded = assertSameOnEveryPath(repository, app);

    assertFalse(recorded.toString().contains(secret), recorded.toString());
    assertEquals("db", recorded.at("/appConfiguration/host").asText());
  }

  private static <T extends EntityInterface<?>> JsonNode assertSameOnEveryPath(
      EntityRepository<T> repository, T entity) {
    String before = JsonUtils.pojoToJson(entity);
    ChangeEvent requestEvent =
        ChangeEventHandler.entityChangeEvent("admin", EventType.ENTITY_UPDATED, entity);
    ChangeEvent asyncEvent =
        JsonUtils.readValue(
            repository
                .buildChangeEventJsonForBulkOperation(entity, EventType.ENTITY_UPDATED, "admin")
                .orElseThrow(),
            ChangeEvent.class);

    JsonNode recorded = JsonUtils.readTree((String) requestEvent.getEntity());
    assertEquals(recorded, JsonUtils.readTree((String) asyncEvent.getEntity()));
    assertEquals(before, JsonUtils.pojoToJson(entity), "recording must not change the entity");
    return recorded;
  }
}
