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
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import org.jdbi.v3.core.Jdbi;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.secrets.SecretsManager.SecretInventory;

/**
 * Reads an entity table page by page and saves through the repository's own storage path, so a
 * moved credential is written, validated and recorded in the ownership ledger exactly as an edit
 * through the API would be, without a new version or change event.
 */
final class RepositorySecretHolder<T extends EntityInterface<?>> implements SecretHolder {
  private static final int PAGE_SIZE = 100;

  /** How one kind of entity exposes and stores its credentials. */
  record Storage<T>(
      BiFunction<T, SecretNamespace, Optional<SecretInventory>> inventory,
      Consumer<T> prepare,
      Consumer<T> store,
      Runnable ownershipLock) {}

  private final EntityRepository<T> repository;
  private final Jdbi jdbi;
  private final Storage<T> storage;

  RepositorySecretHolder(EntityRepository<T> repository, Jdbi jdbi, Storage<T> storage) {
    this.repository = repository;
    this.jdbi = jdbi;
    this.storage = storage;
  }

  @Override
  public String entityType() {
    return repository.getEntityType();
  }

  @Override
  public void forEachRow(Consumer<StoredRow> visitor) {
    String after = "";
    List<StoredRow> page;
    do {
      page = page(after);
      page.forEach(visitor);
      after = page.isEmpty() ? after : page.getLast().id().toString();
    } while (page.size() == PAGE_SIZE);
  }

  @Override
  public Optional<SecretInventory> inventory(StoredRow row, SecretNamespace namespace) {
    T entity = JsonUtils.readValue(row.json(), repository.getEntityClass());
    storage.prepare().accept(entity);
    return storage.inventory().apply(entity, namespace);
  }

  // Ownership lock before the row lock, the order every server write takes them in.
  @Override
  public boolean saveIfUnchanged(StoredRow row, JsonNode updated, Consumer<JsonNode> afterStore) {
    return repository.executeInTransaction(
        () -> {
          storage.ownershipLock().run();
          boolean unchanged = row.json().equals(storedJson(row.id()));
          if (unchanged) {
            store(updated);
            afterStore.accept(JsonUtils.readTree(storedJson(row.id())));
          }
          return unchanged;
        });
  }

  private List<StoredRow> page(String after) {
    return jdbi.withHandle(
        handle ->
            handle
                .createQuery(
                    "SELECT id, json FROM <table> WHERE id > :after ORDER BY id LIMIT :limit")
                .define("table", repository.getDao().getTableName())
                .bind("after", after)
                .bind("limit", PAGE_SIZE)
                .map(
                    (rows, context) ->
                        new StoredRow(
                            UUID.fromString(rows.getString("id")), rows.getString("json")))
                .list());
  }

  private String storedJson(UUID id) {
    return repository.getDao().findJsonByIdForUpdate(id, Include.ALL);
  }

  private void store(JsonNode updated) {
    T entity = JsonUtils.treeToValue(updated, repository.getEntityClass());
    storage.prepare().accept(entity);
    storage.store().accept(entity);
  }
}
