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

package org.openmetadata.service.ontology;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import jakarta.ws.rs.BadRequestException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.openmetadata.schema.entity.data.OntologyChangeSet;
import org.openmetadata.schema.type.OntologyChangeOperation;
import org.openmetadata.service.ontology.OntologyChangePreflight.DeclaredConcepts;

/**
 * Refuses a replacement of a draft's operations that leaves an operation needing a class that only
 * a removed operation of the same draft creates. Such a set cannot apply, and applying is the
 * first time it would otherwise say so.
 */
public final class OntologyDraftNarrowing {
  private OntologyDraftNarrowing() {}

  /**
   * @param replaced the draft with the operations and cursor that replace the stored ones
   * @param stored the operations the draft held before the replacement
   */
  public static void requireNoLostClasses(
      final OntologyChangeSet replaced,
      final List<OntologyChangeOperation> stored,
      final DeclaredConcepts declaredConcepts) {
    if (replaced.getOntology() == null) {
      return;
    }
    final List<OntologyChangeOperation> kept = listOrEmpty(replaced.getOperations());
    final List<OntologyChangeOperation> active = kept.subList(0, replaced.getUndoCursor());
    final Set<String> lost = lostClasses(active, stored);
    if (lost.isEmpty()) {
      return;
    }
    lost.removeAll(declaredConcepts.declared(replaced.getOntology().getId(), lost));
    if (!lost.isEmpty()) {
      throw new BadRequestException(
          "Ontology operations need classes that only removed operations create: "
              + String.join(", ", lost)
              + ". Keep the operation that creates each class, or remove the operations that need"
              + " it.");
    }
  }

  private static Set<String> lostClasses(
      final List<OntologyChangeOperation> active, final List<OntologyChangeOperation> stored) {
    final Set<String> removedCreations =
        new HashSet<>(OntologyChangePreflight.createdConceptIris(stored));
    removedCreations.removeAll(OntologyChangePreflight.createdConceptIris(active));
    if (removedCreations.isEmpty()) {
      return new TreeSet<>();
    }
    final var isDataProperty = OntologyChangePreflight.dataProperties(active);
    return active.stream()
        .flatMap(
            operation ->
                OntologyChangePreflight.neededClassIris(operation, isDataProperty).stream())
        .filter(removedCreations::contains)
        .collect(Collectors.toCollection(TreeSet::new));
  }
}
