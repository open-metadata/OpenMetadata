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

import com.google.common.collect.Lists;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.openmetadata.schema.entity.data.OntologyChangeSet;
import org.openmetadata.schema.type.OntologyChangeEvidence;
import org.openmetadata.schema.type.OntologyChangeOperation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.PreconditionFailedException;
import org.openmetadata.service.ontology.OntologyConceptBindingService.Access;
import org.openmetadata.service.security.Authorizer;

/**
 * The evidence of change set operations as one reader may see it and may write it. A read keeps
 * the entries whose table the reader may view and sets, on each operation that stores evidence, how
 * many it left out. A save stores the entries the reader sends about tables it may view, beside the
 * stored entries it was not shown. One view serves one request, so a table is decided once however
 * many operations, rows and versions name it.
 *
 * <p>A recorded change and a change event have no single reader. They hold the operations {@link
 * #withoutEvidence}, so this view has only the operations of a change set to mask.
 */
public final class OntologyChangeEvidenceView implements UnaryOperator<OntologyChangeSet> {
  /** The most entries an operation stores, as the operation schema bounds its evidence. */
  static final int MAX_ENTRIES = 20;

  private static final int TABLE_BATCH = 500;

  private final ViewableTables tables;
  private final Map<UUID, Boolean> decided = new HashMap<>();

  /** The subset of these tables that the reader may view. A table that is gone is not in it. */
  @FunctionalInterface
  public interface ViewableTables {
    Set<UUID> among(List<UUID> tableIds);
  }

  public OntologyChangeEvidenceView(final ViewableTables tables) {
    this.tables = tables;
  }

  /** The view of one caller, who may view a table when the caller's policies allow ViewBasic. */
  public static OntologyChangeEvidenceView of(final Authorizer authorizer, final Access reader) {
    final OntologyBindingAccess catalog =
        new OntologyBindingAccess(authorizer, Entity::getEntityRepository);
    return new OntologyChangeEvidenceView(
        ids -> catalog.viewable(reader, Entity.TABLE, ids).keySet());
  }

  /** The operations with no evidence, as a recorded change holds them for every reader alike. */
  public static List<OntologyChangeOperation> withoutEvidence(
      final List<OntologyChangeOperation> operations) {
    return listOrEmpty(operations).stream()
        .map(
            operation ->
                listOrEmpty(operation.getEvidence()).isEmpty()
                    ? operation
                    : JsonUtils.deepCopy(operation, OntologyChangeOperation.class)
                        .withEvidence(null))
        .toList();
  }

  /** Masks the operations of one change set in place. */
  @Override
  public OntologyChangeSet apply(final OntologyChangeSet changeSet) {
    applyAll(List.of(changeSet));
    return changeSet;
  }

  /** Masks every change set in place, deciding the tables of all of them in one read. */
  public void applyAll(final Collection<OntologyChangeSet> changeSets) {
    final List<OntologyChangeOperation> operations =
        changeSets.stream()
            .flatMap(changeSet -> listOrEmpty(changeSet.getOperations()).stream())
            .toList();
    decide(operations.stream());
    operations.forEach(this::mask);
  }

  /**
   * The operations to store when the reader saves {@code incoming} over the {@code stored}
   * operations of a draft, or over none when the reader creates the draft. Evidence passes through
   * the reader's view in this direction too. An entry the reader sends about a table it may not
   * view is not stored. Storing it would repeat a withheld entry, and merging the repeat would tell
   * the reader what is withheld. Each stored entry the reader was not shown stays where the draft
   * stores it.
   */
  public List<OntologyChangeOperation> savedByReader(
      final List<OntologyChangeOperation> stored, final List<OntologyChangeOperation> incoming) {
    return savedByReader(stored, incoming, Map.of());
  }

  /** As above, refusing the save when an operation's sight changed since the writer read it. */
  public List<OntologyChangeOperation> savedByReader(
      final List<OntologyChangeOperation> stored,
      final List<OntologyChangeOperation> incoming,
      final Map<UUID, Integer> readWithheldCounts) {
    final Map<UUID, List<OntologyChangeEvidence>> storedEvidence =
        stored.stream()
            .collect(
                Collectors.toMap(
                    OntologyChangeOperation::getId,
                    operation -> listOrEmpty(operation.getEvidence()),
                    (first, second) -> first));
    decide(Stream.concat(stored.stream(), incoming.stream()));
    for (final OntologyChangeOperation operation : incoming) {
      final List<OntologyChangeEvidence> kept = storedEvidence.get(operation.getId());
      requireSameSight(operation, kept, readWithheldCounts.get(operation.getId()));
      if (!listOrEmpty(kept).isEmpty() || !listOrEmpty(operation.getEvidence()).isEmpty()) {
        save(operation, listOrEmpty(kept));
      }
    }
    return incoming;
  }

  /**
   * A writer sends back how many entries its read withheld. When the stored operation withholds a
   * different number from this writer now, a table came into or went out of its sight after the
   * read, and the entries it sends no longer say what it read. The one change it cannot see is a
   * table that becomes visible while another becomes hidden, which leaves the number equal.
   */
  private void requireSameSight(
      final OntologyChangeOperation operation,
      final List<OntologyChangeEvidence> stored,
      final Integer readWithheld) {
    if (stored != null && readWithheld != null) {
      final long withheldNow = stored.stream().filter(entry -> !mayView(entry)).count();
      if (readWithheld.longValue() != withheldNow) {
        throw new PreconditionFailedException(
            "The evidence of operation '"
                + operation.getId()
                + "' changed for you since you read this change set. Read the change set again,"
                + " then save.");
      }
    }
  }

  /**
   * Walks the stored entries in order. A withheld one keeps its place, and the place of a shown one
   * goes to the next entry the reader sent about a table it may view.
   */
  private void save(
      final OntologyChangeOperation operation, final List<OntologyChangeEvidence> stored) {
    final Iterator<OntologyChangeEvidence> sent =
        listOrEmpty(operation.getEvidence()).stream().filter(this::mayView).iterator();
    final List<OntologyChangeEvidence> kept = new ArrayList<>();
    int withheld = 0;
    for (final OntologyChangeEvidence entry : stored) {
      if (!mayView(entry)) {
        kept.add(entry);
        withheld++;
      } else if (sent.hasNext()) {
        kept.add(sent.next());
      }
    }
    sent.forEachRemaining(kept::add);
    if (kept.size() > MAX_ENTRIES) {
      throw OntologyChangeSetValidator.invalid(
          operation,
          "evidence holds at most "
              + MAX_ENTRIES
              + " entries, counting the "
              + withheld
              + " that a read withheld");
    }
    operation.setEvidence(kept);
  }

  private void decide(final Stream<OntologyChangeOperation> operations) {
    final List<UUID> undecided =
        operations
            .flatMap(operation -> listOrEmpty(operation.getEvidence()).stream())
            .map(OntologyChangeEvidence::getTableId)
            .filter(tableId -> !decided.containsKey(tableId))
            .distinct()
            .toList();
    for (final List<UUID> batch : Lists.partition(undecided, TABLE_BATCH)) {
      final Set<UUID> viewable = tables.among(batch);
      batch.forEach(tableId -> decided.put(tableId, viewable.contains(tableId)));
    }
  }

  private void mask(final OntologyChangeOperation operation) {
    final List<OntologyChangeEvidence> stored = listOrEmpty(operation.getEvidence());
    if (!stored.isEmpty()) {
      final List<OntologyChangeEvidence> shown = stored.stream().filter(this::mayView).toList();
      operation.setEvidence(shown);
      operation.setWithheldEvidenceCount(stored.size() - shown.size());
    }
  }

  private boolean mayView(final OntologyChangeEvidence entry) {
    return Boolean.TRUE.equals(decided.get(entry.getTableId()));
  }
}
