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

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.json.JsonPatch;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.core.SecurityContext;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.entity.app.App;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.fernet.Fernet;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.secrets.masker.ConnectionSecretsGuard;
import org.openmetadata.service.security.Authorizer;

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

  /**
   * {@code app}, changed in place, as the caller of {@code securityContext} is shown it: never with
   * the connection or private configuration the app runs with, and with every secret of its
   * configuration masked for anyone but a bot.
   */
  public static App view(Authorizer authorizer, SecurityContext securityContext, App app) {
    app.setOpenMetadataServerConnection(null);
    app.setPrivateConfiguration(null);
    return isBot(authorizer, securityContext) ? app : asPerson(app);
  }

  /**
   * {@code app}, already shown by {@link #view}, as a read of that one app returns it: a bot reads
   * the configuration of an app that is not deleted decrypted, as the app runs with it, and anyone
   * else reads whether the server enables the app.
   */
  public static App viewOne(Authorizer authorizer, SecurityContext securityContext, App app) {
    App result = app;
    if (!isBot(authorizer, securityContext)) {
      app.setEnabled(ApplicationHandler.getInstance().isEnabled(app.getName()));
    } else if (!Boolean.TRUE.equals(app.getDeleted())) {
      result =
          ApplicationHandler.getInstance()
              .appWithDecryptedAppConfiguration(
                  app, Entity.getCollectionDAO(), Entity.getSearchRepository());
    }
    return result;
  }

  /** {@code app}, changed in place, with every secret of its configuration replaced by the mask. */
  public static App asPerson(App app) {
    Map<String, Object> config = shownConfiguration(app);
    return config == null ? app : app.withAppConfiguration(config);
  }

  /**
   * Puts back into a write of {@code app} the secrets its caller was shown masked, from {@code
   * stored}, which is null for a new app. A caller who cannot read the stored secrets enters them
   * again with any other change to the configuration.
   */
  public static void restore(SecurityContext securityContext, App app, App stored) {
    if (!ConnectionSecretsGuard.readsStoredSecrets(securityContext)) {
      requireSecretsReenteredOnChange(app, stored);
    }
    restoreMasked(app, stored);
  }

  /**
   * Whether {@code patch} reads a secret of {@code stored}'s configuration. Applied to the stored
   * app and to a copy with its secrets masked in place, the patch must succeed or fail on both, and
   * give two results a person is shown the same way. A copy, move or test of a secret does not; an
   * edit of anything else, or of a secret at its own path, does. The rule holds for every caller,
   * bots included.
   */
  public static boolean readsSecret(App stored, JsonPatch patch) {
    App storedCopy = JsonUtils.deepCopy(stored, App.class);
    App maskedCopy = asPerson(JsonUtils.deepCopy(stored, App.class));
    return !shownAfter(storedCopy, patch).equals(shownAfter(maskedCopy, patch));
  }

  private static Optional<JsonNode> shownAfter(App app, JsonPatch patch) {
    Optional<JsonNode> shown;
    try {
      shown =
          Optional.of(JsonUtils.valueToTree(asPerson(JsonUtils.applyPatch(app, patch, App.class))));
    } catch (RuntimeException e) {
      // applyPatch reports a patch that does not apply as JsonException, IllegalArgumentException
      // or a plain RuntimeException; only whether it applied matters here.
      shown = Optional.empty();
    }
    return shown;
  }

  private static boolean isBot(Authorizer authorizer, SecurityContext securityContext) {
    return !authorizer.shouldMaskPasswords(securityContext);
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
      Map<String, Object> maskedStored = shownConfiguration(stored);
      Map<String, Object> incomingConfig = JsonUtils.getMap(incoming.getAppConfiguration());
      if (changesConfiguration(incoming, stored)
          && keepsAStoredSecret(maskedStored, incomingConfig)) {
        throw new BadRequestException(SECRETS_REQUIRED);
      }
    }
  }

  /**
   * Whether {@code incoming}, once its masks are restored, differs from {@code stored} outside its
   * secrets. Only the values known to be secret are masked for this, even when a person is shown
   * every value masked, so a change to any other value still counts.
   */
  private static boolean changesConfiguration(App incoming, App stored) {
    App restored = JsonUtils.deepCopy(incoming, App.class);
    restoreMasked(restored, stored);
    Map<String, Object> config = JsonUtils.getMap(restored.getAppConfiguration());
    return config == null || !secretsMasked(stored).equals(secretsMasked(restored));
  }

  private static Map<String, Object> secretsMasked(App app) {
    return masked(JsonUtils.getMap(app.getAppConfiguration()), encrypted(app).orElse(null), false);
  }

  /**
   * {@code app}'s configuration as a person is shown it, or null when it has none. When the app
   * cannot say which values it encrypts, every string is masked.
   */
  private static Map<String, Object> shownConfiguration(App app) {
    Map<String, Object> stored = JsonUtils.getMap(app.getAppConfiguration());
    return stored == null
        ? null
        : encrypted(app)
            .map(encrypted -> masked(stored, encrypted, false))
            .orElseGet(() -> masked(stored, null, true));
  }

  /**
   * The configuration as the app stores it. The app is constructed but not initialized, so reading
   * an app never runs its initialization; empty when the app cannot be constructed or cannot
   * encrypt it.
   */
  @SuppressWarnings("unchecked")
  static Optional<Map<String, Object>> encrypted(App app) {
    Map<String, Object> config = JsonUtils.deepCopy(app.getAppConfiguration(), Map.class);
    Optional<Map<String, Object>> result = Optional.empty();
    try {
      result =
          Optional.of(
              Class.forName(app.getClassName())
                  .asSubclass(AbstractNativeApplication.class)
                  .getDeclaredConstructor(CollectionDAO.class, SearchRepository.class)
                  .newInstance(Entity.getCollectionDAO(), Entity.getSearchRepository())
                  .encryptConfiguration(config));
    } catch (ReflectiveOperationException | RuntimeException e) {
      LOG.warn(
          "Could not read which values app {} encrypts; masking every value of its configuration",
          app.getName(),
          e);
    }
    return result;
  }

  /**
   * {@code stored} with each value that {@code encrypted} or {@code stored} keeps encrypted masked,
   * or with every string masked when {@code all} is set.
   */
  private static Map<String, Object> masked(Map<?, ?> stored, Object encrypted, boolean all) {
    Map<?, ?> encryptedMap = encrypted instanceof Map<?, ?> map ? map : Map.of();
    Map<String, Object> result = new LinkedHashMap<>();
    stored.forEach(
        (key, value) -> result.put((String) key, maskedValue(value, encryptedMap.get(key), all)));
    return result;
  }

  private static Object maskedValue(Object stored, Object encrypted, boolean all) {
    return switch (stored) {
      case Map<?, ?> map -> masked(map, encrypted, all);
      case List<?> list -> maskedList(
          list, encrypted instanceof List<?> other ? other : List.of(), all);
      case String text -> all || isEncrypted(text) || isEncrypted(encrypted) ? PASSWORD_MASK : text;
      case null -> null;
      default -> stored;
    };
  }

  private static List<Object> maskedList(List<?> stored, List<?> encrypted, boolean all) {
    return IntStream.range(0, stored.size())
        .mapToObj(
            i -> maskedValue(stored.get(i), i < encrypted.size() ? encrypted.get(i) : null, all))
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
