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
package org.openmetadata.service.resources.settings;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.openmetadata.schema.settings.SettingsType.LINEAGE_SETTINGS;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import jakarta.json.Json;
import jakarta.json.JsonPatch;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.schema.api.lineage.LineageLayer;
import org.openmetadata.schema.api.lineage.LineageSettings;
import org.openmetadata.schema.api.lineage.PipelineViewMode;
import org.openmetadata.schema.settings.Settings;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.SystemRepository;
import org.openmetadata.service.jdbi3.SystemTokenDAOs.SystemDAO;
import org.openmetadata.service.migration.MigrationValidationClient;
import org.openmetadata.service.resources.system.SystemResource;
import org.openmetadata.service.security.Authorizer;
import org.slf4j.LoggerFactory;

class SettingsHooksTest {

  private static final int REJECTED_DEPTH = 4;
  private static final int ACCEPTED_DEPTH = 3;

  @AfterEach
  void unregisterHook() {
    SettingsHooks.register(LINEAGE_SETTINGS, settings -> {});
  }

  @Test
  void validateRejectsBeforeSaveAndAfterSaveRunsAfter() {
    SystemRepository repository = mock(SystemRepository.class);
    List<String> events = new ArrayList<>();
    when(repository.createOrUpdate(any(Settings.class)))
        .thenAnswer(
            invocation -> {
              events.add("save");
              return Response.ok().build();
            });
    RecordingHook hook = new RecordingHook(events);
    SettingsHooks.register(LINEAGE_SETTINGS, hook);
    SystemResource resource = buildResource(repository);
    Settings rejected = settingsWithDepth(REJECTED_DEPTH);
    Settings accepted = settingsWithDepth(ACCEPTED_DEPTH);

    assertThrows(
        BadRequestException.class,
        () -> resource.createOrUpdateSetting(null, mock(SecurityContext.class), rejected));
    verify(repository, never()).createOrUpdate(rejected);
    assertTrue(hook.saved.isEmpty());

    resource.createOrUpdateSetting(null, mock(SecurityContext.class), accepted);

    assertEquals(List.of("save", "afterSave"), events);
    assertEquals(List.of(accepted), hook.saved);
  }

  @Test
  void afterSaveFailureIsLoggedWithTheTypeAndDoesNotPropagate() {
    SettingsHooks.register(
        LINEAGE_SETTINGS,
        new SettingsHook() {
          @Override
          public void validate(Settings settings) {}

          @Override
          public void afterSave(Settings settings) {
            throw new IllegalStateException("scheduler down");
          }
        });
    Logger logger = (Logger) LoggerFactory.getLogger(SettingsHooks.class);
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    logger.addAppender(appender);
    try {
      assertDoesNotThrow(() -> SettingsHooks.afterSave(settingsWithDepth(ACCEPTED_DEPTH)));
      assertTrue(
          appender.list.stream()
              .anyMatch(
                  event ->
                      event.getLevel() == Level.ERROR
                          && event.getFormattedMessage().contains(LINEAGE_SETTINGS.value())));
    } finally {
      logger.detachAppender(appender);
      appender.stop();
    }
  }

  @Test
  void patchRejectedByTheHookStoresNothingAndAcceptedPatchRunsAfterSave() {
    String stored = JsonUtils.pojoToJson(lineageSettings(2));
    SystemDAO dao = mock(SystemDAO.class);
    when(dao.getConfigJsonWithKey(LINEAGE_SETTINGS.value())).thenReturn(stored);
    when(dao.updateSettingsIfCurrent(anyString(), anyString(), anyString())).thenReturn(1);
    List<String> events = new ArrayList<>();
    RecordingHook hook = new RecordingHook(events);
    SettingsHooks.register(LINEAGE_SETTINGS, hook);
    try (MockedStatic<Entity> entity = mockStatic(Entity.class);
        MockedStatic<MigrationValidationClient> migration =
            mockStatic(MigrationValidationClient.class)) {
      CollectionDAO collectionDao = mock(CollectionDAO.class);
      when(collectionDao.systemDAO()).thenReturn(dao);
      entity.when(Entity::getCollectionDAO).thenReturn(collectionDao);
      MigrationValidationClient migrationClient = mock(MigrationValidationClient.class);
      migration.when(MigrationValidationClient::getInstance).thenReturn(migrationClient);
      SystemRepository repository = new SystemRepository();
      entity.when(Entity::getSystemRepository).thenReturn(repository);
      SystemResource resource = new SystemResource(mock(Authorizer.class));
      SecurityContext context = mock(SecurityContext.class);

      assertThrows(
          BadRequestException.class,
          () ->
              resource.patch(
                  null, context, LINEAGE_SETTINGS.value(), depthReplacement(REJECTED_DEPTH)));
      verify(dao, never()).updateSettingsIfCurrent(anyString(), anyString(), anyString());
      assertTrue(hook.saved.isEmpty());

      resource.patch(null, context, LINEAGE_SETTINGS.value(), depthReplacement(ACCEPTED_DEPTH));

      verify(dao).updateSettingsIfCurrent(anyString(), anyString(), anyString());
      assertEquals(1, hook.saved.size());
    }
  }

  private static JsonPatch depthReplacement(int depth) {
    return Json.createPatchBuilder().replace("/upstreamDepth", depth).build();
  }

  private static Settings settingsWithDepth(int depth) {
    return new Settings().withConfigType(LINEAGE_SETTINGS).withConfigValue(lineageSettings(depth));
  }

  private static LineageSettings lineageSettings(int upstreamDepth) {
    return new LineageSettings()
        .withUpstreamDepth(upstreamDepth)
        .withDownstreamDepth(2)
        .withLineageLayer(LineageLayer.ENTITY_LINEAGE)
        .withPipelineViewMode(PipelineViewMode.NODE);
  }

  private static SystemResource buildResource(SystemRepository repository) {
    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      mockedEntity.when(Entity::getSystemRepository).thenReturn(repository);
      return new SystemResource(mock(Authorizer.class));
    }
  }

  /** Rejects {@link #REJECTED_DEPTH} and records every value handed to its after-save step. */
  private static final class RecordingHook implements SettingsHook {
    private final List<Settings> saved = new ArrayList<>();
    private final List<String> events;

    private RecordingHook(List<String> events) {
      this.events = events;
    }

    @Override
    public void validate(Settings settings) {
      LineageSettings value =
          JsonUtils.convertValue(settings.getConfigValue(), LineageSettings.class);
      if (value.getUpstreamDepth() == REJECTED_DEPTH) {
        throw new BadRequestException("invalid upstream depth");
      }
    }

    @Override
    public void afterSave(Settings settings) {
      events.add("afterSave");
      saved.add(settings);
    }
  }
}
