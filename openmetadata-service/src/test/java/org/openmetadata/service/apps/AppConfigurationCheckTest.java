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
package org.openmetadata.service.apps;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;

import jakarta.ws.rs.core.Response;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.Answers;
import org.mockito.MockedStatic;
import org.openmetadata.service.Entity;
import org.openmetadata.service.apps.bundles.cache.CacheWarmupApp;
import org.openmetadata.service.apps.bundles.insights.DataInsightsReportApp;
import org.openmetadata.service.apps.bundles.rdf.RdfIndexApp;
import org.openmetadata.service.apps.bundles.searchIndex.SearchIndexApp;
import org.openmetadata.service.exception.AppException;
import org.openmetadata.service.jdbi3.CollectionDAO;

class AppConfigurationCheckTest {

  private static final Map<String, Object> BAD_BATCH_SIZE = Map.of("batchSize", "many");

  @Test
  void defaultCheckAcceptsEveryConfiguration() {
    AbstractNativeApplication app = new AbstractNativeApplication(null, null);

    assertDoesNotThrow(() -> app.validateConfigForSave(Map.of("anything", Map.of("at", "all"))));
  }

  @Test
  void searchIndexAppRefusesAStringBatchSize() {
    SearchIndexApp app = new SearchIndexApp(null, null);

    AppException refused =
        assertThrows(AppException.class, () -> app.validateConfigForSave(BAD_BATCH_SIZE));

    assertRefusedWith("Invalid App Configuration: Cannot deserialize value of type", refused);
    assertDoesNotThrow(() -> app.validateConfigForSave(Map.of("batchSize", 100)));
  }

  @Test
  void cacheWarmupAppRefusesAStringBatchSize() {
    CacheWarmupApp app = new CacheWarmupApp(null, null);

    AppException refused =
        assertThrows(AppException.class, () -> app.validateConfigForSave(BAD_BATCH_SIZE));

    assertRefusedWith("Invalid App Configuration: Cannot deserialize value of type", refused);
    assertDoesNotThrow(() -> app.validateConfigForSave(Map.of("batchSize", 100)));
  }

  @Test
  void rdfIndexAppRefusesAStringBatchSize() {
    RdfIndexApp app = new RdfIndexApp(null, null);

    AppException refused =
        assertThrows(AppException.class, () -> app.validateConfigForSave(BAD_BATCH_SIZE));

    assertEquals("Invalid App Configuration", refused.getMessage());
    assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), refused.getResponse().getStatus());
    assertDoesNotThrow(() -> app.validateConfigForSave(Map.of("batchSize", 100)));
  }

  @Test
  void dataInsightsReportAppRefusesAStringFlag() {
    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      entity
          .when(Entity::getCollectionDAO)
          .thenReturn(mock(CollectionDAO.class, Answers.RETURNS_DEEP_STUBS));
      DataInsightsReportApp app = new DataInsightsReportApp(null, null);

      AppException refused =
          assertThrows(
              AppException.class, () -> app.validateConfigForSave(Map.of("sendToAdmins", "maybe")));

      assertRefusedWith("Invalid DataInsightsReportAppConfig configuration: ", refused);
      assertDoesNotThrow(() -> app.validateConfigForSave(Map.of("sendToAdmins", false)));
    }
  }

  private static void assertRefusedWith(String messagePrefix, AppException refused) {
    assertTrue(refused.getMessage().startsWith(messagePrefix), refused.getMessage());
    assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), refused.getResponse().getStatus());
  }
}
