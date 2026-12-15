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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.schema.settings.SettingsType.LINEAGE_SETTINGS;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.settings.Settings;
import org.slf4j.LoggerFactory;

/**
 * The registry's own logic. What a refusal does to a stored value is pinned end to end by {@code
 * SystemResourceIT#settingsHookRefusalStoresNothingOnPutAndPatch}.
 */
class SettingsHooksTest {

  @AfterEach
  void unregisterHook() {
    SettingsHooks.register(LINEAGE_SETTINGS, settings -> {});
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
      assertDoesNotThrow(
          () -> SettingsHooks.afterSave(new Settings().withConfigType(LINEAGE_SETTINGS)));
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
}
