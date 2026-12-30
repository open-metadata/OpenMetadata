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
import static org.openmetadata.service.ontology.OntologyCountRules.JOIN_HOLDERS_PER_CLASS;
import static org.openmetadata.service.ontology.OntologyCountRules.ROWS_PER_CLASS;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.BinaryOperator;
import java.util.function.ToLongFunction;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.openmetadata.schema.api.data.NativeOntologyCount;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.ColumnProfile;
import org.openmetadata.schema.type.EntityProfile;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.TableProfile;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.BindingRow;
import org.openmetadata.service.jdbi3.OntologyConceptBindingStore;
import org.openmetadata.service.jdbi3.TimeSeriesDAOs.ProfilerDataTimeSeriesDAO;
import org.openmetadata.service.ontology.OntologyConceptBindingService.Access;
import org.openmetadata.service.ontology.OntologyCountRules.ClassRows;
import org.openmetadata.service.ontology.OntologyCountRules.Facts;
import org.openmetadata.service.ontology.OntologyCountRules.Relation;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * Reads what {@link OntologyCountRules} needs for the classes and relations of one response, and
 * applies the rules. Each kind is read once for the whole response, whatever the number of classes
 * and relations: the binding rows of all classes in one statement, their identity tables in one
 * batch read, and the latest table profiles and the latest column profiles in one statement each.
 * Nothing is stored and nothing is sent to the database that a table is bound to.
 */
final class OntologyCountReader {
  /** The ids, among {@code references}, that the caller may perform {@code operation} on. */
  @FunctionalInterface
  interface Visibility {
    Set<UUID> viewable(
        Access access, List<EntityReference> references, MetadataOperation operation);
  }

  /** The counts of one response. */
  record Counts(Map<UUID, NativeOntologyCount> records, Map<Relation, NativeOntologyCount> links) {
    static final Counts NONE = new Counts(Map.of(), Map.of());
  }

  private final CollectionDAO dao;
  private final OntologyConceptBindingStore store;
  private final OntologyBindingAccess catalog;
  private final Visibility visibility;

  OntologyCountReader(
      final CollectionDAO dao,
      final OntologyConceptBindingStore store,
      final OntologyBindingAccess catalog,
      final Visibility visibility) {
    this.dao = dao;
    this.store = store;
    this.catalog = catalog;
    this.visibility = visibility;
  }

  /**
   * @param classes the classes whose records are asked for
   * @param relations the relations whose links are asked for; their classes are read too
   */
  Counts read(final Access access, final Collection<UUID> classes, final List<Relation> relations) {
    final Set<UUID> all = new LinkedHashSet<>(classes);
    relations.forEach(
        relation -> {
          all.add(relation.subject());
          all.add(relation.object());
        });
    if (all.isEmpty()) {
      return Counts.NONE;
    }
    final Map<UUID, ClassRows> firstRows =
        classRows(all, store.identityFirstTables(all, ROWS_PER_CLASS), ROWS_PER_CLASS);
    final Facts first = facts(access, firstRows.values());
    final Set<UUID> checked = new HashSet<>();
    final Set<UUID> deleted = new HashSet<>();
    markDeleted(firstRows.values(), checked, deleted);
    final Map<UUID, ClassRows> rows = readInFull(firstRows, relations, first.withDeleted(deleted));
    markDeleted(rows.values(), checked, deleted);
    final Facts facts = first.withDeleted(deleted);
    final Map<UUID, NativeOntologyCount> records = new LinkedHashMap<>();
    for (final UUID id : classes) {
      final var count = OntologyCountRules.records(rows.get(id), facts);
      if (count != null) {
        records.put(id, count);
      }
    }
    final Map<Relation, NativeOntologyCount> links = new LinkedHashMap<>();
    for (final Relation relation : relations) {
      final var count = OntologyCountRules.links(relation, rows, facts);
      if (count != null) {
        links.put(relation, count);
      }
    }
    return new Counts(records, links);
  }

  /**
   * The classes whose rows hold no confirmed join onto the table of a relation they hold and that
   * were cut by the first read, read again as the statements of the mapping read them: the
   * identity row and up to {@link OntologyCountRules#JOIN_HOLDERS_PER_CLASS} - 1 contributing
   * rows, in one more statement for each group of classes that keeps it within one scan page. A
   * page where no class is cut runs no more statement.
   */
  private Map<UUID, ClassRows> readInFull(
      final Map<UUID, ClassRows> rows, final List<Relation> relations, final Facts facts) {
    final Set<UUID> cut = new LinkedHashSet<>();
    for (final Relation relation : relations) {
      if (OntologyCountRules.needsAFullRead(relation, rows, facts)) {
        cut.add(relation.subject());
      }
    }
    if (cut.isEmpty()) {
      return rows;
    }
    final Map<UUID, ClassRows> wide = new LinkedHashMap<>(rows);
    wide.putAll(
        classRows(
            cut, store.joinHolderTables(cut, JOIN_HOLDERS_PER_CLASS), JOIN_HOLDERS_PER_CLASS));
    return wide;
  }

  /**
   * Adds to {@code deleted} the contributing tables, among the rows that hold a join and are not
   * yet {@code checked}, that do not exist. One statement for all of them, and none when no such
   * row holds a join.
   */
  private void markDeleted(
      final Collection<ClassRows> classes, final Set<UUID> checked, final Set<UUID> deleted) {
    final List<BindingRow> holding =
        classes.stream()
            .flatMap(rows -> rows.rows().stream())
            .filter(row -> row.role() == OntologyBindingRole.CONTRIBUTING)
            .filter(row -> listOrEmpty(row.columns()).stream().anyMatch(c -> c.getJoin() != null))
            .filter(row -> !checked.contains(row.assetId()))
            .toList();
    if (holding.isEmpty()) {
      return;
    }
    final Set<UUID> live = store.liveAssets(holding).keySet();
    for (final BindingRow row : holding) {
      checked.add(row.assetId());
      if (!live.contains(row.assetId())) {
        deleted.add(row.assetId());
      }
    }
  }

  private static Map<UUID, ClassRows> classRows(
      final Collection<UUID> ids, final List<BindingRow> read, final int perClass) {
    final Map<UUID, List<BindingRow>> byClass = new HashMap<>();
    read.forEach(row -> byClass.computeIfAbsent(row.conceptId(), id -> new ArrayList<>()).add(row));
    final Map<UUID, ClassRows> rows = new LinkedHashMap<>();
    for (final UUID id : ids) {
      final List<BindingRow> own = byClass.getOrDefault(id, List.of());
      final List<BindingRow> ordered =
          Stream.concat(
                  own.stream().filter(row -> row.role() == OntologyBindingRole.IDENTITY),
                  own.stream().filter(row -> row.role() != OntologyBindingRole.IDENTITY))
              .toList();
      rows.put(id, new ClassRows(id, ordered, own.size() >= perClass));
    }
    return rows;
  }

  private Facts facts(final Access access, final Collection<ClassRows> classes) {
    final List<BindingRow> identities =
        classes.stream().map(ClassRows::identity).filter(Objects::nonNull).toList();
    final Map<UUID, Table> tables =
        catalog.viewableTables(access, identities.stream().map(BindingRow::assetId).toList());
    final Set<UUID> permitted =
        tables.isEmpty()
            ? Set.of()
            : visibility.viewable(
                access,
                tables.values().stream().map(Table::getEntityReference).toList(),
                MetadataOperation.VIEW_DATA_PROFILE);
    final List<BindingRow> profiled =
        identities.stream()
            .filter(row -> tables.containsKey(row.assetId()) && permitted.contains(row.assetId()))
            .toList();
    return new Facts(
        tables, permitted, tableProfiles(profiled, tables), columnProfiles(profiled, tables));
  }

  private Map<UUID, TableProfile> tableProfiles(
      final List<BindingRow> profiled, final Map<UUID, Table> tables) {
    final Map<String, TableProfile> byFqn =
        latest(
            profiled.stream()
                .map(row -> tables.get(row.assetId()).getFullyQualifiedName())
                .toList(),
            ProfilerDataTimeSeriesDAO.TABLE_PROFILE_EXTENSION,
            TableProfile.class,
            TableProfile::getTimestamp,
            OntologyCountReader::sampledOverWhole);
    final Map<UUID, TableProfile> byId = new HashMap<>();
    for (final BindingRow row : profiled) {
      final var profile = byFqn.get(tables.get(row.assetId()).getFullyQualifiedName());
      if (profile != null) {
        byId.put(row.assetId(), profile);
      }
    }
    return byId;
  }

  /** The profile of the column paths that a class's counts can read, by column name. */
  private Map<String, ColumnProfile> columnProfiles(
      final List<BindingRow> profiled, final Map<UUID, Table> tables) {
    final List<String> fqns = new ArrayList<>();
    for (final BindingRow row : profiled) {
      final Table table = tables.get(row.assetId());
      for (final List<String> path : OntologyCountRules.profiledPaths(row)) {
        final var column = OntologyBindingRules.resolveColumn(table, path);
        if (column != null && column.getFullyQualifiedName() != null) {
          fqns.add(column.getFullyQualifiedName());
        }
      }
    }
    return latest(
        fqns.stream().distinct().toList(),
        ProfilerDataTimeSeriesDAO.TABLE_COLUMN_PROFILE_EXTENSION,
        ColumnProfile.class,
        ColumnProfile::getTimestamp,
        (first, second) -> first);
  }

  /**
   * The newest stored profile of each entity, by fully qualified name, from one statement. Two
   * profiles with one timestamp are told apart by {@code tie}.
   */
  private <T> Map<String, T> latest(
      final List<String> fqns,
      final String extension,
      final Class<T> type,
      final ToLongFunction<T> timestamp,
      final BinaryOperator<T> tie) {
    if (fqns.isEmpty()) {
      return Map.of();
    }
    final Map<String, String> byHash =
        fqns.stream()
            .distinct()
            .collect(Collectors.toMap(FullyQualifiedName::buildHash, fqn -> fqn, (a, b) -> a));
    final Map<String, T> latest = new HashMap<>();
    for (final var record :
        dao.profilerDataTimeSeriesDao().getLatestExtensionsBatch(fqns, extension)) {
      final var entity = JsonUtils.readValue(record.json(), EntityProfile.class);
      final String fqn = byHash.get(record.entityFQNHash());
      if (entity == null || entity.getProfileData() == null || fqn == null) {
        continue;
      }
      final T profile = JsonUtils.convertValue(entity.getProfileData(), type);
      latest.merge(
          fqn,
          profile,
          (first, second) ->
              timestamp.applyAsLong(first) == timestamp.applyAsLong(second)
                  ? tie.apply(first, second)
                  : timestamp.applyAsLong(first) > timestamp.applyAsLong(second) ? first : second);
    }
    return latest;
  }

  /**
   * Two table profiles with one timestamp can come from different operations. The one that
   * records a sample is kept, so a doubt never makes a sampled profile look whole.
   */
  private static TableProfile sampledOverWhole(
      final TableProfile first, final TableProfile second) {
    return first.getProfileSample() != null || second.getProfileSample() == null ? first : second;
  }
}
