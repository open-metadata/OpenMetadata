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
package org.openmetadata.service.resources.rbac;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import jakarta.json.Json;
import jakarta.ws.rs.core.SecurityContext;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.schema.api.configuration.RbacPreferencesUpdate;
import org.openmetadata.schema.configuration.RbacPreferences;
import org.openmetadata.schema.settings.SettingsType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.SystemRepository;
import org.openmetadata.service.jdbi3.SystemTokenDAOs.SystemDAO;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.policyenforcement.PolicyEnforcement;

/** The PUT and PATCH answers carry the warnings the stored preferences raised. */
class RbacPreferencesResourceTest {
  private static final String WARNING = "Knowledge Graph enforcement is on, but ...";

  private MockedStatic<Entity> entityMock;
  private SystemRepository systemRepository;
  private SystemDAO systemDAO;
  private RbacPreferencesResource resource;

  @BeforeEach
  void setUp() {
    entityMock = mockStatic(Entity.class);
    systemRepository = mock(SystemRepository.class);
    systemDAO = mock(SystemDAO.class);
    final CollectionDAO collectionDAO = mock(CollectionDAO.class);
    when(collectionDAO.systemDAO()).thenReturn(systemDAO);
    entityMock.when(Entity::getSystemRepository).thenReturn(systemRepository);
    entityMock.when(Entity::getCollectionDAO).thenReturn(collectionDAO);
    resource = new RbacPreferencesResource(mock(Authorizer.class));
  }

  @AfterEach
  void tearDown() {
    entityMock.close();
  }

  @Test
  void putReturnsTheStoredPreferencesWithTheirWarnings() {
    when(systemRepository.updateSetting(any())).thenReturn(List.of(WARNING));

    final RbacPreferencesUpdate stored =
        resource.update(mock(SecurityContext.class), graphEnforcement(true));

    assertTrue(Boolean.TRUE.equals(stored.getPolicyEnforcement().getKnowledgeGraph().getEnabled()));
    assertEquals(List.of(WARNING), stored.getWarnings());
  }

  @Test
  void patchReturnsThePatchedPreferencesWithTheirWarnings() {
    final String original = JsonUtils.pojoToJson(PolicyEnforcement.defaults());
    when(systemDAO.getConfigJsonWithKey(SettingsType.RBAC_PREFERENCES.value()))
        .thenReturn(original);
    when(systemRepository.replaceSettingIfCurrent(any(), eq(original)))
        .thenReturn(List.of(WARNING));

    final RbacPreferencesUpdate stored =
        resource.patch(
            mock(SecurityContext.class),
            Json.createPatchBuilder()
                .replace("/policyEnforcement/knowledgeGraph/enabled", true)
                .build());

    assertTrue(Boolean.TRUE.equals(stored.getPolicyEnforcement().getKnowledgeGraph().getEnabled()));
    assertEquals(List.of(WARNING), stored.getWarnings());
  }

  @Test
  void anAnswerWithoutWarningsLeavesTheFieldOut() {
    when(systemRepository.updateSetting(any())).thenReturn(List.of());

    final RbacPreferencesUpdate stored =
        resource.update(mock(SecurityContext.class), graphEnforcement(false));

    assertNull(stored.getWarnings());
    assertFalse(JsonUtils.pojoToJson(stored).contains("warnings"), JsonUtils.pojoToJson(stored));
  }

  private static RbacPreferences graphEnforcement(final boolean enabled) {
    final RbacPreferences preferences = PolicyEnforcement.defaults();
    preferences.getPolicyEnforcement().getKnowledgeGraph().setEnabled(enabled);
    return preferences;
  }
}
