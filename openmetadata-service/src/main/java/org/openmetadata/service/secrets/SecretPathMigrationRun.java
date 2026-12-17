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
import jakarta.ws.rs.core.Response;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.sdk.exception.WebServiceException;
import org.openmetadata.service.exception.SecretsManagerException;
import org.openmetadata.service.fernet.Fernet;
import org.openmetadata.service.secrets.MovedSecrets.MovedSecret;
import org.openmetadata.service.secrets.SecretHolder.StoredRow;
import org.openmetadata.service.secrets.SecretPathMigration.Deployment;
import org.openmetadata.service.secrets.SecretPathMigration.Mode;
import org.openmetadata.service.secrets.SecretPathMigration.Options;
import org.openmetadata.service.secrets.SecretPathMigrationReport.Count;
import org.openmetadata.service.secrets.SecretPathMigrationReport.Deletion;
import org.openmetadata.service.secrets.SecretsManager.SecretInventory;
import org.openmetadata.service.secrets.SecretsManagerUpdateExtension.PathMigration;
import org.openmetadata.service.secrets.StoredReferences.StoredReference;

/**
 * One run of {@link SecretPathMigration}, in passes over every stored row:
 *
 * <ol>
 *   <li>move each owner's own secrets from their old ids, recording every move;
 *   <li>re-point references other rows hold to a moved secret;
 *   <li>count what is left, and collect which recorded old names a row still refers to;
 *   <li>with {@code --delete-old}, delete old copies an earlier run recorded that nothing refers to.
 * </ol>
 *
 * In report mode the same passes only count.
 */
@Slf4j
final class SecretPathMigrationRun {

  /** How a stored reference relates to the namespace being moved away from. */
  private enum Kind {
    /** The owner's own secret at the id the old settings built for that field. */
    OWN,
    /** Already under the current namespace. */
    CURRENT,
    /** Another owner's secret under the old namespace. */
    SHARED,
    /** Under the old namespace, inside a value the entity's schema does not describe. */
    UNTYPED,
    /** A path someone entered, outside both namespaces. */
    FOREIGN
  }

  private final Deployment deployment;
  private final SecretsManager manager;
  private final SecretNamespace from;
  private final boolean apply;
  private final boolean deleteOld;
  private final EntityCacheEviction cache;
  private final Fernet fernet = Fernet.getInstance();
  private final String oldPrefix;
  private final String currentPrefix;
  private final SecretPathMigrationReport report;
  private int failedRows;

  SecretPathMigrationRun(Deployment deployment, Options options, EntityCacheEviction cache) {
    this.deployment = deployment;
    this.manager = deployment.manager();
    this.from = options.from();
    this.apply = options.mode() == Mode.APPLY;
    this.deleteOld = options.deleteOld();
    this.cache = cache;
    this.oldPrefix = manager.referencePrefix(from);
    this.currentPrefix = manager.referencePrefix(manager.namespace());
    this.report = new SecretPathMigrationReport(oldPrefix, currentPrefix, apply);
  }

  SecretPathMigrationReport execute() {
    Map<String, MovedSecret> earlierMoves = deployment.movedSecrets().all();
    Set<String> ownNames = new HashSet<>();
    forEachRow((holder, row) -> moveOwnSecrets(holder, row, ownNames));
    Moves moves = moves(earlierMoves, ownNames);
    if (apply) {
      writeServerConnection();
    }
    forEachRow((holder, row) -> repointSharedReferences(holder, row, moves));
    checkWhatIsLeftThenDeleteOldCopies(moves, earlierMoves);
    migrateExtensions();
    return report;
  }

  // An old copy is deleted only when every row was read: a row that failed may still refer to it.
  private void checkWhatIsLeftThenDeleteOldCopies(
      Moves moves, Map<String, MovedSecret> earlierMoves) {
    Set<String> referenced = new HashSet<>();
    int failuresBefore = failedRows;
    forEachRow(
        (holder, row) -> checkWhatIsLeft(holder, row, moves.names(), earlierMoves, referenced));
    if (apply && deleteOld) {
      deleteOldCopies(earlierMoves.values(), referenced, failedRows == failuresBefore);
    }
  }

  /** In report mode nothing is recorded yet, so a secret also counts as moved once it would be. */
  private Moves moves(Map<String, MovedSecret> earlierMoves, Set<String> ownNames) {
    Map<String, MovedSecret> recorded = apply ? deployment.movedSecrets().all() : earlierMoves;
    Set<String> names = new HashSet<>(recorded.keySet());
    if (!apply) {
      names.addAll(ownNames);
    }
    return new Moves(recorded, Set.copyOf(names));
  }

  private void forEachRow(BiConsumer<SecretHolder, StoredRow> visitor) {
    deployment
        .holders()
        .forEach(holder -> holder.forEachRow(row -> visitSafely(holder, row, visitor)));
  }

  private void visitSafely(
      SecretHolder holder, StoredRow row, BiConsumer<SecretHolder, StoredRow> visitor) {
    try {
      visitor.accept(holder, row);
    } catch (RuntimeException e) {
      failedRows++;
      LOG.warn("Could not process [{}] {}: {}", holder.entityType(), row.id(), failure(e));
      report.problem(holder.entityType(), row.id().toString(), failure(e), Count.FAILED);
    }
  }

  // Pass 1: the owner's own secrets.

  private void moveOwnSecrets(SecretHolder holder, StoredRow row, Set<String> ownNames) {
    holder
        .inventory(row, from)
        .ifPresent(inventory -> moveOwnSecrets(holder, row, inventory, ownNames));
  }

  private void moveOwnSecrets(
      SecretHolder holder, StoredRow row, SecretInventory inventory, Set<String> ownNames) {
    List<StoredReference> own = ownReferences(row, inventory);
    own.forEach(reference -> ownNames.add(canonical(reference.name())));
    Map<String, String> values = readValues(holder, row, own);
    if (!values.isEmpty() && apply) {
      move(holder, row, own, values);
    } else if (!values.isEmpty()) {
      report.count(holder.entityType(), Count.TO_MOVE, values.size());
    }
  }

  private List<StoredReference> ownReferences(StoredRow row, SecretInventory inventory) {
    Set<String> own = canonical(manager.ownReferences(inventory));
    return StoredReferences.in(row.tree(), fernet).stream()
        .filter(reference -> own.contains(canonical(reference.name())))
        .toList();
  }

  private Map<String, String> readValues(
      SecretHolder holder, StoredRow row, List<StoredReference> own) {
    Map<String, String> values = new HashMap<>();
    own.stream()
        .map(StoredReference::name)
        .collect(Collectors.toCollection(LinkedHashSet::new))
        .forEach(name -> readValue(holder, row, name).ifPresent(value -> values.put(name, value)));
    return values;
  }

  private Optional<String> readValue(SecretHolder holder, StoredRow row, String name) {
    Optional<String> value = Optional.empty();
    try {
      value = manager.findSecretValue(SecretsManager.SECRET_FIELD_PREFIX + name);
      if (value.isEmpty()) {
        report.problem(holder.entityType(), entityName(row), name, Count.MISSING);
      }
    } catch (SecretsManagerException e) {
      report.problem(holder.entityType(), entityName(row), name, Count.UNREADABLE);
    }
    return value;
  }

  private void move(
      SecretHolder holder, StoredRow row, List<StoredReference> own, Map<String, String> values) {
    JsonNode updated = row.tree();
    own.stream()
        .filter(reference -> values.containsKey(reference.name()))
        .forEach(
            reference ->
                StoredReferences.replace(
                    updated, reference.pointer(), fernet.encrypt(values.get(reference.name()))));
    Consumer<JsonNode> recordMoves = stored -> recordMoves(holder, row, own, values, stored);
    save(holder, row, updated, recordMoves, Count.MOVED, values.size());
  }

  private void recordMoves(
      SecretHolder holder,
      StoredRow row,
      List<StoredReference> own,
      Map<String, String> values,
      JsonNode stored) {
    own.stream()
        .filter(reference -> values.containsKey(reference.name()))
        .forEach(reference -> recordMove(holder, row, reference, stored));
  }

  private void recordMove(
      SecretHolder holder, StoredRow row, StoredReference reference, JsonNode stored) {
    Optional<String> moved =
        StoredReferences.at(stored, reference.pointer(), fernet).filter(this::isCurrent);
    if (moved.isPresent()) {
      deployment.movedSecrets().record(reference.name(), moved.get());
    } else {
      LOG.warn(
          "[{}] {} no longer holds a reference at {}; its move was not recorded",
          holder.entityType(),
          row.id(),
          reference.pointer());
    }
  }

  // Pass 2: references other rows hold to a moved secret.

  /** The moves recorded so far, and every name that counts as moved in this run. */
  private record Moves(Map<String, MovedSecret> recorded, Set<String> names) {}

  private void repointSharedReferences(SecretHolder holder, StoredRow row, Moves moves) {
    holder
        .inventory(row, from)
        .ifPresent(inventory -> repointSharedReferences(holder, row, inventory, moves));
  }

  // Only references the entity's schema describes go back through its storage path.
  private void repointSharedReferences(
      SecretHolder holder, StoredRow row, SecretInventory inventory, Moves moves) {
    Set<String> typed = canonical(inventory.references());
    Set<String> ownHere = apply ? Set.of() : canonical(manager.ownReferences(inventory));
    List<StoredReference> movedAway =
        StoredReferences.in(row.tree(), fernet).stream()
            .filter(reference -> typed.contains(canonical(reference.name())))
            .filter(reference -> !ownHere.contains(canonical(reference.name())))
            .filter(reference -> moves.names().contains(canonical(reference.name())))
            .toList();
    if (!movedAway.isEmpty() && apply) {
      repoint(holder, row, movedAway, moves.recorded());
    } else if (!movedAway.isEmpty()) {
      report.count(holder.entityType(), Count.REPOINTED, movedAway.size());
    }
  }

  private void repoint(
      SecretHolder holder,
      StoredRow row,
      List<StoredReference> movedAway,
      Map<String, MovedSecret> moves) {
    JsonNode updated = row.tree();
    movedAway.forEach(
        reference ->
            StoredReferences.replace(
                updated,
                reference.pointer(),
                SecretsManager.SECRET_FIELD_PREFIX + moves.get(canonical(reference.name())).to()));
    save(holder, row, updated, stored -> {}, Count.REPOINTED, movedAway.size());
  }

  private void save(
      SecretHolder holder,
      StoredRow row,
      JsonNode updated,
      Consumer<JsonNode> afterStore,
      Count done,
      int amount) {
    try {
      if (holder.saveIfUnchanged(row, updated, afterStore)) {
        report.count(holder.entityType(), done, amount);
        cache.evict(holder.entityType(), row.id(), row.fullyQualifiedName());
      } else {
        report.problem(holder.entityType(), entityName(row), "", Count.CHANGED);
      }
    } catch (RuntimeException e) {
      LOG.warn("Could not save [{}] {}: {}", holder.entityType(), row.id(), failure(e));
      report.problem(holder.entityType(), entityName(row), failure(e), Count.FAILED);
    }
  }

  // Pass 3: what is left, and which recorded old names a row still refers to.

  private void checkWhatIsLeft(
      SecretHolder holder,
      StoredRow row,
      Set<String> movedNames,
      Map<String, MovedSecret> deletable,
      Set<String> referenced) {
    List<StoredReference> references = StoredReferences.in(row.tree(), fernet);
    references.stream()
        .map(reference -> canonical(reference.name()))
        .filter(deletable::containsKey)
        .forEach(referenced::add);
    holder
        .inventory(row, from)
        .ifPresent(inventory -> countLeft(holder, row, references, inventory, movedNames));
  }

  private void countLeft(
      SecretHolder holder,
      StoredRow row,
      List<StoredReference> references,
      SecretInventory inventory,
      Set<String> movedNames) {
    Set<String> own = canonical(manager.ownReferences(inventory));
    Set<String> typed = canonical(inventory.references());
    references.forEach(
        reference -> countLeft(holder, row, reference, kindOf(reference, own, typed), movedNames));
  }

  private void countLeft(
      SecretHolder holder,
      StoredRow row,
      StoredReference reference,
      Kind kind,
      Set<String> movedNames) {
    switch (kind) {
      case OWN -> countLeftAtOldId(holder, Count.REMAINING);
      case SHARED -> countLeftAtOldId(
          holder,
          movedNames.contains(canonical(reference.name())) ? Count.REMAINING : Count.SHARED_KEPT);
      case UNTYPED -> report.problem(
          holder.entityType(), entityName(row), reference.name(), Count.UNTYPED);
      case CURRENT, FOREIGN -> {}
    }
  }

  // In report mode the first two passes already count what is still at an old id.
  private void countLeftAtOldId(SecretHolder holder, Count count) {
    if (apply || count == Count.SHARED_KEPT) {
      report.count(holder.entityType(), count, 1);
    }
  }

  private Kind kindOf(StoredReference reference, Set<String> own, Set<String> typed) {
    String name = canonical(reference.name());
    Kind kind;
    if (own.contains(name)) {
      kind = Kind.OWN;
    } else if (name.startsWith(currentPrefix)) {
      kind = Kind.CURRENT;
    } else if (!name.startsWith(oldPrefix)) {
      kind = Kind.FOREIGN;
    } else {
      kind = typed.contains(name) ? Kind.SHARED : Kind.UNTYPED;
    }
    return kind;
  }

  // Pass 4: old copies an earlier run moved.

  private void deleteOldCopies(
      Collection<MovedSecret> earlierMoves, Set<String> referenced, boolean everyRowRead) {
    earlierMoves.forEach(
        move -> report.deletion(move.from(), deleteOldCopy(move, referenced, everyRowRead)));
  }

  private Deletion deleteOldCopy(MovedSecret move, Set<String> referenced, boolean everyRowRead) {
    Deletion outcome;
    if (!everyRowRead) {
      outcome = Deletion.KEPT_SCAN_INCOMPLETE;
    } else if (referenced.contains(canonical(move.from()))) {
      outcome = Deletion.KEPT_REFERENCED;
    } else if (readQuietly(move.to()).isEmpty()) {
      outcome = Deletion.KEPT_TARGET_UNREADABLE;
    } else {
      outcome = delete(move);
    }
    return outcome;
  }

  private Optional<String> readQuietly(String name) {
    Optional<String> value = Optional.empty();
    try {
      value = manager.findSecretValue(SecretsManager.SECRET_FIELD_PREFIX + name);
    } catch (SecretsManagerException e) {
      LOG.warn("Could not read moved secret [{}] ({})", name, e.getClass().getSimpleName());
    }
    return value;
  }

  private Deletion delete(MovedSecret move) {
    Deletion outcome = Deletion.DELETED;
    try {
      manager.deleteStoredSecret(move.from());
      deployment.movedSecrets().forget(move.from());
    } catch (RuntimeException e) {
      LOG.warn("Could not delete old secret [{}] ({})", move.from(), e.getClass().getSimpleName());
      outcome = Deletion.FAILED;
    }
    return outcome;
  }

  // Credentials stored outside the entity rows.

  // Deploying a pipeline refers to these without writing them, so they must exist at the new ids.
  private void writeServerConnection() {
    try {
      manager.encryptOpenMetadataConnection(deployment.serverConnection().get(), true);
    } catch (RuntimeException e) {
      LOG.warn("Could not write the server connection secrets: {}", failure(e));
      report.serverConnectionFailed(failure(e));
    }
  }

  private void migrateExtensions() {
    deployment
        .extensions()
        .get()
        .forEach(extension -> report.extension(extension.name(), migrate(extension)));
  }

  private PathMigration migrate(SecretsManagerUpdateExtension extension) {
    PathMigration outcome = PathMigration.PENDING;
    try {
      outcome = extension.migrateSecretPaths(from, apply);
    } catch (RuntimeException e) {
      LOG.error("Extension [{}] could not move its secrets: {}", extension.name(), failure(e));
    }
    return outcome;
  }

  private boolean isCurrent(String name) {
    return canonical(name).startsWith(currentPrefix);
  }

  private String canonical(String name) {
    return manager.canonicalSecretName(name);
  }

  private Set<String> canonical(Collection<String> names) {
    return names.stream().map(this::canonical).collect(Collectors.toSet());
  }

  private static String entityName(StoredRow row) {
    String name = row.fullyQualifiedName();
    return name != null ? name : row.id().toString();
  }

  /** Provider errors may carry credential material; only a deliberate 400 names its cause. */
  private static String failure(RuntimeException e) {
    return e instanceof WebServiceException webServiceException
            && webServiceException.getResponse() != null
            && webServiceException.getResponse().getStatus()
                == Response.Status.BAD_REQUEST.getStatusCode()
        ? e.getMessage()
        : e.getClass().getSimpleName();
  }
}
