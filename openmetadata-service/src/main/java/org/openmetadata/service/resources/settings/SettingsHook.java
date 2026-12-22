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

import jakarta.ws.rs.BadRequestException;
import org.openmetadata.schema.settings.Settings;

/** Steps a settings type runs around its save, registered with {@link SettingsHooks}. */
public interface SettingsHook {

  /**
   * Checks the settings before they are stored.
   *
   * @throws BadRequestException when the value is refused; nothing is stored then
   */
  void validate(Settings settings);

  /** Runs once the settings are stored and the settings cache is invalidated. */
  default void afterSave(Settings settings) {}
}
