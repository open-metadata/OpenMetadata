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

package org.openmetadata.service.secrets;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.secrets.SecretsManager.SecretInventory;

/** One kind of entity whose stored rows can hold credentials this deployment wrote. */
interface SecretHolder {

  /** A stored row exactly as the database holds it. */
  record StoredRow(UUID id, String json) {
    JsonNode tree() {
      return JsonUtils.readTree(json);
    }

    String fullyQualifiedName() {
      return tree().path("fullyQualifiedName").asText(null);
    }
  }

  String entityType();

  /** Calls {@code visitor} with every stored row, soft-deleted ones included. */
  void forEachRow(Consumer<StoredRow> visitor);

  /**
   * The row's credentials, measured against the ids built under {@code namespace}. Empty when the
   * row's entity cannot hold credentials, such as a user who is not a bot.
   */
  Optional<SecretInventory> inventory(StoredRow row, SecretNamespace namespace);

  /**
   * In one transaction, saves {@code updated} through the entity's storage path and passes the row
   * as stored afterwards to {@code afterStore}, unless the row no longer reads as {@code row}.
   *
   * @return whether the row was saved
   */
  boolean saveIfUnchanged(StoredRow row, JsonNode updated, Consumer<JsonNode> afterStore);
}
