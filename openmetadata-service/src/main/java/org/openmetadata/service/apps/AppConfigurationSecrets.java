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
import java.util.Objects;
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
   * stored secrets. ADR:2026-10-24-a-masked-connection-secret-is-kept-only-while-the-endpoint-is-unchanged
   */
  public static void requireSecretsReenteredOnChange(App incoming, App stored) {
    if (stored == null || stored.getAppConfiguration() == null) {
      return;
    }
    Map<String, Object> storedConfig = JsonUtils.getMap(stored.getAppConfiguration());
    Map<String, Object> maskedStored = masked(storedConfig, encrypted(stored));
    Map<String, Object> incomingConfig = JsonUtils.getMap(incoming.getAppConfiguration());
    boolean changed =
        incomingConfig == null || !maskedStored.equals(masked(incomingConfig, encrypted(incoming)));
    if (changed && keepsAStoredSecret(maskedStored, storedConfig, incomingConfig)) {
      throw new BadRequestException(SECRETS_REQUIRED);
    }
  }

  /**
   * The configuration as the app stores it. The app is constructed but not initialized, so reading
   * an app never runs its initialization; an app that cannot be constructed leaves it as it is.
   */
  @SuppressWarnings("unchecked")
  static Map<String, Object> encrypted(App app) {
    Map<String, Object> config = JsonUtils.deepCopy(app.getAppConfiguration(), Map.class);
    try {
      return Class.forName(app.getClassName())
          .asSubclass(AbstractNativeApplication.class)
          .getDeclaredConstructor(CollectionDAO.class, SearchRepository.class)
          .newInstance(Entity.getCollectionDAO(), Entity.getSearchRepository())
          .encryptConfiguration(config);
    } catch (ReflectiveOperationException | RuntimeException e) {
      LOG.debug("Could not read the encrypted configuration of app {}", app.getName(), e);
      return config;
    }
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
    if (stored instanceof Map<?, ?> map) {
      return masked(map, encrypted);
    }
    if (stored instanceof List<?> list) {
      return maskedList(list, encrypted instanceof List<?> other ? other : List.of());
    }
    boolean secret = stored instanceof String && (isEncrypted(stored) || isEncrypted(encrypted));
    return secret ? PASSWORD_MASK : stored;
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
    if (incoming instanceof Map<?, ?> map) {
      return restored(map, stored);
    }
    if (incoming instanceof List<?> list) {
      return restoredList(list, stored instanceof List<?> other ? other : List.of());
    }
    return PASSWORD_MASK.equals(incoming) ? storedSecret(stored) : incoming;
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
    return value;
  }

  /** Whether {@code incoming} holds, where {@code maskedStored} has a mask, the stored secret. */
  static boolean keepsAStoredSecret(Object maskedStored, Object stored, Object incoming) {
    if (maskedStored instanceof Map<?, ?> map) {
      return map.keySet().stream()
          .anyMatch(key -> keepsAStoredSecret(map.get(key), at(stored, key), at(incoming, key)));
    }
    if (maskedStored instanceof List<?> list) {
      return IntStream.range(0, list.size())
          .anyMatch(i -> keepsAStoredSecret(list.get(i), at(stored, i), at(incoming, i)));
    }
    return PASSWORD_MASK.equals(maskedStored) && sameSecret(stored, incoming);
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

  private static boolean sameSecret(Object stored, Object incoming) {
    return stored instanceof String storedValue
        && incoming instanceof String incomingValue
        && Objects.equals(decrypted(storedValue), decrypted(incomingValue));
  }

  private static String decrypted(String value) {
    return Fernet.getInstance().decryptIfApplies(value);
  }
}
