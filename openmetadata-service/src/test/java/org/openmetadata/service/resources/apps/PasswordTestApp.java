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

package org.openmetadata.service.resources.apps;

import static org.openmetadata.service.secrets.masker.PasswordEntityMasker.PASSWORD_MASK;

import jakarta.ws.rs.BadRequestException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import org.openmetadata.service.apps.AbstractNativeApplication;
import org.openmetadata.service.fernet.Fernet;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.search.SearchRepository;

/**
 * An app that keeps every {@code password} of its configuration Fernet-encrypted, at any depth, as
 * the apps with secrets do. Its save check refuses a configuration that still holds the mask, so a
 * test sees whether the server checks a configuration before restoring its masked secrets.
 */
public class PasswordTestApp extends AbstractNativeApplication {
  public static final String PASSWORD_KEY = "password";
  public static final String MASK_REACHED_SAVE_CHECK = "The save check received a masked secret";

  public PasswordTestApp(CollectionDAO collectionDAO, SearchRepository searchRepository) {
    super(collectionDAO, searchRepository);
  }

  @Override
  public void validateConfigForSave(Map<String, Object> config) {
    if (config.toString().contains(PASSWORD_MASK)) {
      throw new BadRequestException(MASK_REACHED_SAVE_CHECK);
    }
  }

  @Override
  protected Map<String, Object> encryptConfiguration(Map<String, Object> appConfig) {
    return withPasswords(appConfig, Fernet.getInstance()::encryptIfApplies);
  }

  @Override
  protected Map<String, Object> decryptConfiguration(Map<String, Object> appConfig) {
    return withPasswords(appConfig, Fernet.getInstance()::decryptIfApplies);
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> withPasswords(
      Map<String, Object> config, UnaryOperator<String> transform) {
    Map<String, Object> result = new LinkedHashMap<>();
    config.forEach((key, value) -> result.put(key, withPasswords(key, value, transform)));
    return result;
  }

  @SuppressWarnings("unchecked")
  private static Object withPasswords(String key, Object value, UnaryOperator<String> transform) {
    return switch (value) {
      case Map<?, ?> map -> withPasswords((Map<String, Object>) map, transform);
      case List<?> list -> list.stream().map(item -> withPasswords(key, item, transform)).toList();
      case String text -> PASSWORD_KEY.equals(key) && !text.isEmpty()
          ? transform.apply(text)
          : text;
      case null -> null;
      default -> value;
    };
  }
}
