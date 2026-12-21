/*
 *  Copyright 2021 Collate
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

import static org.openmetadata.service.secrets.masker.PasswordEntityMasker.PASSWORD_MASK;

import jakarta.ws.rs.BadRequestException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.entity.app.App;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.fernet.Fernet;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.search.SearchRepository;

/**
 * The secrets of an app's configuration as people read and write them. A secret is a value the app
 * keeps Fernet-encrypted ({@link AbstractNativeApplication#encryptConfiguration}): people read it as
 * the mask, and a write that sends the mask back keeps the stored value.
 * ADR:2026-12-03-application-configuration-secrets-are-returned-masked-to-people
 */
@Slf4j
public final class AppConfigurationSecrets {
  static final String SECRETS_REQUIRED =
      "The app configuration changed, so enter its secrets again.";
  static final String NO_STORED_SECRET =
      "A masked value in the app configuration has no stored secret to keep. Enter the secret.";

  private AppConfigurationSecrets() {}

  /** {@code app} with every secret of its configuration replaced by the mask. */
  public static App masked(App app) {
    Map<String, Object> stored = JsonUtils.getMap(app.getAppConfiguration());
    return stored == null ? app : app.withAppConfiguration(masked(stored, encrypted(app)));
  }

  /**
   * Replaces each mask in {@code incoming}'s configuration with the value stored at the same place
   * in {@code stored}, which is null for a new app. A mask with no stored value is refused.
   */
  public static void restoreMasked(App incoming, App stored) {
    Map<String, Object> incomingConfig = JsonUtils.getMap(incoming.getAppConfiguration());
    if (incomingConfig != null) {
      Object storedConfig = stored == null ? null : stored.getAppConfiguration();
      incoming.setAppConfiguration(restored(incomingConfig, JsonUtils.getMap(storedConfig)));
    }
  }

  /**
   * Refuses a write that keeps one of {@code stored}'s secrets while changing anything else in the
   * configuration, so the secret is entered again with the change. For callers who cannot read the
   * stored secrets. {@code incoming} is the app as the caller sent it, before {@link
   * #restoreMasked}: a secret is kept where it is the mask or an encrypted value, and entered where
   * it was typed, even when the stored value is the same text.
   * ADR:2026-10-24-a-masked-connection-secret-is-kept-only-while-the-endpoint-is-unchanged
   */
  public static void requireSecretsReenteredOnChange(App incoming, App stored) {
    if (stored != null && stored.getAppConfiguration() != null) {
      Map<String, Object> maskedStored =
          masked(JsonUtils.getMap(stored.getAppConfiguration()), encrypted(stored));
      Map<String, Object> incomingConfig = JsonUtils.getMap(incoming.getAppConfiguration());
      if (changesConfiguration(incoming, stored, maskedStored)
          && keepsAStoredSecret(maskedStored, incomingConfig)) {
        throw new BadRequestException(SECRETS_REQUIRED);
      }
    }
  }

  /** Whether {@code incoming}, once its masks are restored, differs from {@code stored}. */
  private static boolean changesConfiguration(
      App incoming, App stored, Map<String, Object> maskedStored) {
    App restored = JsonUtils.deepCopy(incoming, App.class);
    restoreMasked(restored, stored);
    Map<String, Object> config = JsonUtils.getMap(restored.getAppConfiguration());
    return config == null || !maskedStored.equals(masked(config, encrypted(restored)));
  }

  /**
   * The configuration as the app stores it. The app is constructed but not initialized, so reading
   * an app never runs its initialization; an app that cannot be constructed leaves it as it is.
   */
  @SuppressWarnings("unchecked")
  static Map<String, Object> encrypted(App app) {
    Map<String, Object> config = JsonUtils.deepCopy(app.getAppConfiguration(), Map.class);
    Map<String, Object> result = config;
    try {
      result =
          Class.forName(app.getClassName())
              .asSubclass(AbstractNativeApplication.class)
              .getDeclaredConstructor(CollectionDAO.class, SearchRepository.class)
              .newInstance(Entity.getCollectionDAO(), Entity.getSearchRepository())
              .encryptConfiguration(config);
    } catch (ReflectiveOperationException | RuntimeException e) {
      LOG.debug("Could not read the encrypted configuration of app {}", app.getName(), e);
    }
    return result;
  }

  /** {@code stored} with each value that {@code encrypted} or {@code stored} keeps encrypted masked. */
  static Map<String, Object> masked(Map<?, ?> stored, Object encrypted) {
    Map<?, ?> encryptedMap = encrypted instanceof Map<?, ?> map ? map : Map.of();
    Map<String, Object> result = new LinkedHashMap<>();
    stored.forEach(
        (key, value) -> result.put((String) key, maskedValue(value, encryptedMap.get(key))));
    return result;
  }

  private static Object maskedValue(Object stored, Object encrypted) {
    return switch (stored) {
      case Map<?, ?> map -> masked(map, encrypted);
      case List<?> list -> maskedList(list, encrypted instanceof List<?> other ? other : List.of());
      case String text -> isEncrypted(text) || isEncrypted(encrypted) ? PASSWORD_MASK : text;
      case null -> null;
      default -> stored;
    };
  }

  private static List<Object> maskedList(List<?> stored, List<?> encrypted) {
    return IntStream.range(0, stored.size())
        .mapToObj(i -> maskedValue(stored.get(i), i < encrypted.size() ? encrypted.get(i) : null))
        .collect(ArrayList::new, ArrayList::add, ArrayList::addAll);
  }

  private static boolean isEncrypted(Object value) {
    return value instanceof String text && Fernet.isTokenized(text);
  }

  static Map<String, Object> restored(Map<?, ?> incoming, Object stored) {
    Map<?, ?> storedMap = stored instanceof Map<?, ?> map ? map : Map.of();
    Map<String, Object> result = new LinkedHashMap<>();
    incoming.forEach(
        (key, value) -> result.put((String) key, restoredValue(value, storedMap.get(key))));
    return result;
  }

  private static Object restoredValue(Object incoming, Object stored) {
    return switch (incoming) {
      case Map<?, ?> map -> restored(map, stored);
      case List<?> list -> restoredList(list, stored instanceof List<?> other ? other : List.of());
      case String text -> PASSWORD_MASK.equals(text) ? storedSecret(stored) : text;
      case null -> null;
      default -> incoming;
    };
  }

  private static List<Object> restoredList(List<?> incoming, List<?> stored) {
    return IntStream.range(0, incoming.size())
        .mapToObj(i -> restoredValue(incoming.get(i), i < stored.size() ? stored.get(i) : null))
        .collect(ArrayList::new, ArrayList::add, ArrayList::addAll);
  }

  private static Object storedSecret(Object stored) {
    if (!(stored instanceof String value) || PASSWORD_MASK.equals(value)) {
      throw new BadRequestException(NO_STORED_SECRET);
    }
    return stored;
  }

  /** Whether {@code incoming} keeps, where {@code maskedStored} has a mask, the stored secret. */
  static boolean keepsAStoredSecret(Object maskedStored, Object incoming) {
    return switch (maskedStored) {
      case Map<?, ?> map -> map.keySet().stream()
          .anyMatch(key -> keepsAStoredSecret(map.get(key), at(incoming, key)));
      case List<?> list -> IntStream.range(0, list.size())
          .anyMatch(i -> keepsAStoredSecret(list.get(i), at(incoming, i)));
      case null -> false;
      default -> PASSWORD_MASK.equals(maskedStored) && keepsSecret(incoming);
    };
  }

  private static Object at(Object node, Object key) {
    Object child = null;
    if (node instanceof Map<?, ?> map) {
      child = map.get(key);
    } else if (node instanceof List<?> list && key instanceof Integer i && i < list.size()) {
      child = list.get(i);
    }
    return child;
  }

  /**
   * Whether a value as sent keeps the stored secret rather than entering one: the mask, or an
   * encrypted value, which only the server writes.
   */
  private static boolean keepsSecret(Object incoming) {
    return PASSWORD_MASK.equals(incoming) || isEncrypted(incoming);
  }
}
