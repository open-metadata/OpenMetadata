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

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.EntityExtensionDAO;

/**
 * The secrets {@code migrate-secret-paths} copied to a new id, kept in {@code entity_extension}.
 * They are the only secrets its {@code --delete-old} deletes, and the targets references held by
 * other configurations are re-pointed to.
 */
final class MovedSecrets {
  static final String EXTENSION = "secrets.movedPath";
  private static final int PAGE_SIZE = 100;

  record MovedSecret(String from, String to) {}

  private final Supplier<EntityExtensionDAO> dao;
  private final SecretsManager manager;

  /** The DAO is looked up on each call, so a call inside a transaction joins it. */
  MovedSecrets(Supplier<EntityExtensionDAO> dao, SecretsManager manager) {
    this.dao = dao;
    this.manager = manager;
  }

  /** Every recorded move, keyed by the canonical name it moved from. */
  Map<String, MovedSecret> all() {
    Map<String, MovedSecret> moves = new HashMap<>();
    String after = "";
    List<String> page;
    do {
      page = dao.get().listExtensionIds(EXTENSION, after, PAGE_SIZE);
      page.forEach(id -> addMove(moves, UUID.fromString(id)));
      after = page.isEmpty() ? after : page.getLast();
    } while (page.size() == PAGE_SIZE);
    return Map.copyOf(moves);
  }

  void record(String from, String to) {
    dao.get()
        .insert(idFor(from), EXTENSION, EXTENSION, JsonUtils.pojoToJson(new MovedSecret(from, to)));
  }

  void forget(String from) {
    dao.get().delete(idFor(from), EXTENSION);
  }

  private void addMove(Map<String, MovedSecret> moves, UUID id) {
    String json = dao.get().getExtension(id, EXTENSION);
    if (json != null) {
      MovedSecret move = JsonUtils.readValue(json, MovedSecret.class);
      moves.put(manager.canonicalSecretName(move.from()), move);
    }
  }

  private UUID idFor(String from) {
    String key = EXTENSION + ":" + manager.canonicalSecretName(from);
    return UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8));
  }
}
