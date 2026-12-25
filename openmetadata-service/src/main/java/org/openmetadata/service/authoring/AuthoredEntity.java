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

package org.openmetadata.service.authoring;

import java.util.UUID;
import java.util.function.Function;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.CatalogExceptionMessage;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.EntityDAO;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.KnowledgePageRepository;

/**
 * A type of entity whose text is drafted and reviewed before it is published. Adding a type here is
 * all it takes for it to have drafts, comments and suggestions.
 */
record AuthoredEntity<T extends EntityInterface<?>>(
    EntityRepository<T> repository, Class<T> type, Function<CollectionDAO, EntityDAO<T>> rows) {

  static AuthoredEntity<?> of(String entityType) {
    if (!Entity.PAGE.equals(entityType)) {
      throw new IllegalArgumentException(
          String.format("Text of entity type '%s' cannot be drafted or reviewed", entityType));
    }
    KnowledgePageRepository pages =
        (KnowledgePageRepository) Entity.getEntityRepository(Entity.PAGE);
    return new AuthoredEntity<>(pages, pages.getEntityClass(), CollectionDAO::knowledgePageDAO);
  }

  String entityType() {
    return repository.getEntityType();
  }

  /** An archived entity keeps its comments, so it counts as there. */
  void requireStored(UUID id) {
    repository.find(id, Include.ALL, false);
  }

  T find(UUID id) {
    return repository.find(id, Include.NON_DELETED, false);
  }

  /** Reads the entity and holds its row until the transaction ends, so its writers take turns. */
  T lock(CollectionDAO transaction, UUID id) {
    String json = rows.apply(transaction).findJsonByIdForUpdate(id, Include.NON_DELETED);
    if (json == null) {
      throw EntityNotFoundException.byMessage(
          CatalogExceptionMessage.entityNotFound(entityType(), id));
    }
    return JsonUtils.readValue(json, type);
  }
}
