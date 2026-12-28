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
package org.openmetadata.service.search.lineage;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;

/** The database side of the lineage walk's check on references the search index does not have. */
@Slf4j
final class LineageEntities {

  private LineageEntities() {}

  /** The first of these references whose entity exists, deleted or not; one query per type. */
  static Optional<EntityReference> firstExisting(List<EntityReference> references) {
    return references.stream()
        .filter(reference -> reference.getType() != null)
        .collect(
            Collectors.groupingBy(
                EntityReference::getType, LinkedHashMap::new, Collectors.toList()))
        .entrySet()
        .stream()
        .map(type -> firstExistingOfType(type.getKey(), type.getValue()))
        .flatMap(Optional::stream)
        .findFirst();
  }

  private static Optional<EntityReference> firstExistingOfType(
      String type, List<EntityReference> references) {
    Optional<EntityReference> existing;
    try {
      existing = firstById(type, references).or(() -> firstByName(type, references));
    } catch (EntityNotFoundException e) {
      LOG.debug("No {} entities to check missing lineage references against", type, e);
      existing = Optional.empty();
    }
    return existing;
  }

  private static Optional<EntityReference> firstById(
      String type, List<EntityReference> references) {
    List<UUID> ids =
        references.stream().map(EntityReference::getId).filter(Objects::nonNull).toList();
    return ids.isEmpty()
        ? Optional.empty()
        : Entity.getEntityReferencesByIds(type, ids, Include.ALL).stream().findFirst();
  }

  private static Optional<EntityReference> firstByName(
      String type, List<EntityReference> references) {
    return references.stream()
        .filter(reference -> reference.getId() == null)
        .filter(reference -> existsByName(type, reference))
        .findFirst();
  }

  private static boolean existsByName(String type, EntityReference reference) {
    boolean exists;
    try {
      exists =
          Entity.getEntityReferenceByName(type, reference.getFullyQualifiedName(), Include.ALL)
              != null;
    } catch (EntityNotFoundException e) {
      exists = false;
    }
    return exists;
  }
}
