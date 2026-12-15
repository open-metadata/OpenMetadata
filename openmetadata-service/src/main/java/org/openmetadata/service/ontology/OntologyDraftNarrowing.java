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
import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;
import org.openmetadata.schema.entity.data.OntologyChangeSet;
import org.openmetadata.schema.type.OntologyChangeOperation;
import org.openmetadata.schema.type.OntologyChangeOperationType;
import org.openmetadata.service.ontology.OntologyChangePreflight.DeclaredConcepts;

/**
 * Refuses a replacement of a draft's operations that leaves an operation needing a class that only
 * a removed operation of the same draft creates. Such a set cannot apply, and applying is the
 * first time it would otherwise say so.
 */
public final class OntologyDraftNarrowing {
  private static final String REMOVED_HEAD =
      "Ontology operations need classes that only removed operations create: ";
  private static final String REMOVED_TAIL =
      ". Keep the operation that creates each class, or remove the operations that need it.";
  private static final String UNDONE_HEAD =
      "Ontology operations need classes that only kept operations past the undo cursor create: ";
  private static final String UNDONE_TAIL =
      ". Move the undo cursor past the operation that creates each class, or remove the operations"
          + " that need it.";

  private OntologyDraftNarrowing() {}

  /**
   * Refuses a replacement in which a kept operation needs a class that a redo or an apply of the
   * kept operations would not have created before it. The operation at index {@code i} is active
   * together with {@code kept[0 .. max(i + 1, cursor))}, whatever the cursor is now, because a redo
   * moves the cursor forward one operation at a time. A class the operations before it do not
   * create makes the draft fail at apply when a stored operation created it: when it is created by
   * no kept operation, the removed one is to blame, and when a kept operation past the cursor
   * creates it, the cursor is.
   *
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
    final Set<String> storedCreations = OntologyChangePreflight.createdConceptIris(stored);
    final Map<String, Integer> firstCreation = firstCreations(kept);
    final Set<String> removed = new TreeSet<>();
    final Set<String> undone = new TreeSet<>();
    final Map<Integer, Predicate<URI>> dataPropertiesBefore = new HashMap<>();
    for (int index = 0; index < kept.size(); index++) {
      final int reachable = Math.max(index + 1, replaced.getUndoCursor());
      final var isDataProperty =
          dataPropertiesBefore.computeIfAbsent(
              reachable, end -> OntologyChangePreflight.dataProperties(kept.subList(0, end)));
      for (final String needed :
          OntologyChangePreflight.neededClassIris(kept.get(index), isDataProperty)) {
        final Integer created = firstCreation.get(needed);
        if (storedCreations.contains(needed) && (created == null || created >= reachable)) {
          (created == null ? removed : undone).add(needed);
        }
      }
    }
    final Set<String> lost = new TreeSet<>(removed);
    lost.addAll(undone);
    if (lost.isEmpty()) {
      return;
    }
    final Set<String> declared = declaredConcepts.declared(replaced.getOntology().getId(), lost);
    removed.removeAll(declared);
    undone.removeAll(declared);
    if (!removed.isEmpty() || !undone.isEmpty()) {
      throw new BadRequestException(refusal(removed, undone));
    }
  }

  private static String refusal(final Set<String> removed, final Set<String> undone) {
    final List<String> sentences = new ArrayList<>();
    if (!removed.isEmpty()) {
      sentences.add(REMOVED_HEAD + String.join(", ", removed) + REMOVED_TAIL);
    }
    if (!undone.isEmpty()) {
      sentences.add(UNDONE_HEAD + String.join(", ", undone) + UNDONE_TAIL);
    }
    return String.join(" ", sentences);
  }

  private static Map<String, Integer> firstCreations(final List<OntologyChangeOperation> kept) {
    final Map<String, Integer> first = new HashMap<>();
    for (int index = 0; index < kept.size(); index++) {
      final OntologyChangeOperation operation = kept.get(index);
      if (operation.getOperationType() == OntologyChangeOperationType.UPSERT_CONCEPT
          && operation.getConcept() != null) {
        first.putIfAbsent(operation.getConcept().getIri().toString(), index);
      }
    }
    return first;
  }
}
