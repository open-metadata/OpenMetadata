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

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.settings.Settings;
import org.openmetadata.schema.settings.SettingsType;

/**
 * Registry of the {@link SettingsHook} each settings type runs when an administrator saves it.
 * Bounded by {@link SettingsType}: one hook per type, a later registration replaces the earlier.
 */
@Slf4j
public final class SettingsHooks {
  private static final Map<SettingsType, SettingsHook> HOOKS =
      Collections.synchronizedMap(new EnumMap<>(SettingsType.class));

  private SettingsHooks() {}

  public static void register(SettingsType type, SettingsHook hook) {
    HOOKS.put(type, hook);
  }

  /** Removes the type's hook, so its saves run no validation and no after-save step. */
  public static void unregister(SettingsType type) {
    HOOKS.remove(type);
  }

  /** Runs the type's validation before the save; a type without a hook accepts any value. */
  public static void validate(Settings settings) {
    hookFor(settings).ifPresent(hook -> hook.validate(settings));
  }

  /** Runs the type's after-save step. A failure is logged and never undoes the save. */
  public static void afterSave(Settings settings) {
    hookFor(settings).ifPresent(hook -> runAfterSave(hook, settings));
  }

  private static Optional<SettingsHook> hookFor(Settings settings) {
    return Optional.ofNullable(HOOKS.get(settings.getConfigType()));
  }

  private static void runAfterSave(SettingsHook hook, Settings settings) {
    try {
      hook.afterSave(settings);
    } catch (RuntimeException e) {
      LOG.error("After-save step of settings type {} failed", settings.getConfigType().value(), e);
    }
  }
}
