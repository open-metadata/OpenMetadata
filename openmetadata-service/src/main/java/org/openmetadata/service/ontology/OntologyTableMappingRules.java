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

import java.net.URI;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.openmetadata.schema.api.data.OntologyStatementVersionRead;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.OntologyColumnBinding;
import org.openmetadata.schema.type.OntologyColumnJoin;
import org.openmetadata.schema.type.OntologyPropertyKind;
import org.openmetadata.schema.type.OntologyRowFilter;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.BindingRow;
import org.openmetadata.service.ontology.OntologyTableMapping.Applies;
import org.openmetadata.service.ontology.OntologyTableMapping.Broken;
import org.openmetadata.service.ontology.OntologyTableMapping.ClassMapping;
import org.openmetadata.service.ontology.OntologyTableMapping.ColumnPair;
import org.openmetadata.service.ontology.OntologyTableMapping.DataColumn;
import org.openmetadata.service.ontology.OntologyTableMapping.Join;
import org.openmetadata.service.ontology.OntologyTableMapping.RelationColumn;
import org.openmetadata.service.ontology.OntologyTableMapping.RowFilterState;
import org.openmetadata.service.ontology.OntologyTableMapping.TableBinding;
import org.openmetadata.service.ontology.OntologyTableMapping.TableRef;
import org.openmetadata.service.ontology.sql.TypedValues;

/**
 * Turns what one read found into the table mapping a caller may see. Nothing here reads a database
 * or a policy. The caller passes what exists and which of it the reader may view, and this decides
 * what is listed and what is counted.
 */
final class OntologyTableMappingRules {
  private static final String FILTER_COLUMN_GONE =
      "The row filter of table %s names a column that the table no longer has";
  private static final String FILTER_VALUE_UNPARSED =
      "A value of the row filter of table %s no longer parses as the data type of column %s";

  private OntologyTableMappingRules() {}

  /**
   * What one read found.
   *
   * @param rows the table rows of the classes, whether or not their tables exist
   * @param tables every existing table that a row binds or a column joins, by id
   * @param viewableTables the ids among {@code tables} that the reader may view
   * @param classes the classes that the version declares, by id
   * @param viewableClasses the ids among {@code classes} that the reader may view
   * @param properties the properties that the version declares, by id
   * @param viewableProperties the ids among {@code properties} that the reader may view
   * @param parents the named parents of each class by IRI, as far up as the version declares them
   */
  record Facts(
      OntologyStatementVersionRead version,
      List<BindingRow> rows,
      Map<UUID, Table> tables,
      Set<UUID> viewableTables,
      Map<UUID, OntologyConcept> classes,
      Set<UUID> viewableClasses,
      Map<UUID, OntologyProperty> properties,
      Set<UUID> viewableProperties,
      Map<String, Set<String>> parents) {}

  /** What a build leaves out, collected as it goes. */
  private static final class Hidden {
    private final Set<UUID> tables = new HashSet<>();
    private final Set<UUID> properties = new HashSet<>();
  }

  static OntologyTableMapping build(final Facts facts) {
    final List<BindingRow> bound =
        facts.rows().stream()
            .filter(row -> facts.tables().containsKey(row.assetId()))
            .filter(row -> facts.classes().containsKey(row.conceptId()))
            .toList();
    final Map<UUID, List<BindingRow>> byClass =
        bound.stream().collect(Collectors.groupingBy(BindingRow::conceptId));
    final Hidden hidden = new Hidden();
    bound.stream()
        .map(BindingRow::assetId)
        .filter(id -> !facts.viewableTables().contains(id))
        .forEach(hidden.tables::add);
    bound.stream()
        .filter(row -> facts.viewableTables().contains(row.assetId()))
        .flatMap(row -> listOrEmpty(row.columns()).stream())
        .map(column -> facts.properties().get(column.getPropertyId()))
        .filter(
            property -> property != null && !facts.viewableProperties().contains(property.getId()))
        .forEach(property -> hidden.properties.add(property.getId()));
    final Map<UUID, List<URI>> identityClasses = identityClasses(facts, bound);
    final List<ClassMapping> classes =
        byClass.entrySet().stream()
            .filter(entry -> facts.viewableClasses().contains(entry.getKey()))
            .map(entry -> mapped(facts, entry, identityClasses, hidden))
            .sorted(Comparator.comparing(mapping -> mapping.iri().toString()))
            .toList();
    final int hiddenClasses =
        (int) byClass.keySet().stream().filter(id -> !facts.viewableClasses().contains(id)).count();
    return new OntologyTableMapping(
        facts.version(), classes, hidden.tables.size(), hiddenClasses, hidden.properties.size());
  }

  /** The viewable classes whose identity table is each table, in IRI order. */
  private static Map<UUID, List<URI>> identityClasses(
      final Facts facts, final List<BindingRow> bound) {
    return bound.stream()
        .filter(row -> row.role() == OntologyBindingRole.IDENTITY)
        .filter(row -> facts.viewableClasses().contains(row.conceptId()))
        .collect(
            Collectors.groupingBy(
                BindingRow::assetId,
                Collectors.mapping(
                    row -> facts.classes().get(row.conceptId()).getIri(),
                    Collectors.collectingAndThen(
                        Collectors.toList(),
                        iris ->
                            iris.stream().sorted(Comparator.comparing(URI::toString)).toList()))));
  }

  private static ClassMapping mapped(
      final Facts facts,
      final Map.Entry<UUID, List<BindingRow>> entry,
      final Map<UUID, List<URI>> identityClasses,
      final Hidden hidden) {
    final OntologyConcept type = facts.classes().get(entry.getKey());
    final List<TableBinding> tables =
        entry.getValue().stream()
            .filter(row -> facts.viewableTables().contains(row.assetId()))
            .sorted(byRoleThenName(facts))
            .map(row -> binding(facts, row, identityClasses, hidden))
            .toList();
    return new ClassMapping(type.getIri(), type.getId(), tables);
  }

  private static Comparator<BindingRow> byRoleThenName(final Facts facts) {
    return Comparator.comparingInt((BindingRow row) -> rank(row.role()))
        .thenComparing(row -> facts.tables().get(row.assetId()).getFullyQualifiedName());
  }

  private static int rank(final OntologyBindingRole role) {
    if (role == OntologyBindingRole.IDENTITY) {
      return 0;
    }
    return role == OntologyBindingRole.CONTRIBUTING ? 1 : 2;
  }

  private static TableBinding binding(
      final Facts facts,
      final BindingRow row,
      final Map<UUID, List<URI>> identityClasses,
      final Hidden hidden) {
    final Table table = facts.tables().get(row.assetId());
    final List<DataColumn> data = new ArrayList<>();
    final List<RelationColumn> relations = new ArrayList<>();
    final List<List<String>> absent = new ArrayList<>();
    final List<List<String>> missing = new ArrayList<>();
    for (final OntologyColumnBinding column : listOrEmpty(row.columns())) {
      final OntologyProperty property = facts.properties().get(column.getPropertyId());
      if (OntologyBindingRules.resolveColumn(table, column.getColumnPath()) == null) {
        if (property == null || facts.viewableProperties().contains(property.getId())) {
          missing.add(column.getColumnPath());
        }
      } else if (property == null) {
        absent.add(column.getColumnPath());
      } else if (facts.viewableProperties().contains(property.getId())) {
        listed(facts, column, property, identityClasses, hidden, data, relations);
      }
    }
    return new TableBinding(
        new TableRef(
            table.getId(),
            table.getFullyQualifiedName(),
            table.getServiceType() == null ? null : table.getServiceType().value(),
            listOrEmpty(table.getColumns())),
        row.role(),
        listOrEmpty(row.subjectKey()),
        filterState(table, row.rowFilter()),
        List.copyOf(data),
        List.copyOf(relations),
        List.copyOf(absent),
        List.copyOf(missing));
  }

  private static void listed(
      final Facts facts,
      final OntologyColumnBinding column,
      final OntologyProperty property,
      final Map<UUID, List<URI>> identityClasses,
      final Hidden hidden,
      final List<DataColumn> data,
      final List<RelationColumn> relations) {
    if (property.getKind() == OntologyPropertyKind.DATA) {
      data.add(new DataColumn(property.getIri(), column.getColumnPath()));
    } else if (property.getKind() == OntologyPropertyKind.OBJECT) {
      relation(facts, column, property, identityClasses, hidden).ifPresent(relations::add);
    }
  }

  private static Optional<RelationColumn> relation(
      final Facts facts,
      final OntologyColumnBinding column,
      final OntologyProperty property,
      final Map<UUID, List<URI>> identityClasses,
      final Hidden hidden) {
    final OntologyColumnJoin join = column.getJoin();
    if (join == null) {
      return Optional.of(new RelationColumn(property.getIri(), column.getColumnPath(), null));
    }
    final UUID target = join.getTargetAssetId();
    if (!facts.tables().containsKey(target)) {
      return Optional.empty();
    }
    if (!facts.viewableTables().contains(target)) {
      hidden.tables.add(target);
      return Optional.empty();
    }
    final List<URI> objects =
        identityClasses.getOrDefault(target, List.of()).stream()
            .filter(iri -> inRange(facts, property, iri))
            .toList();
    return Optional.of(
        new RelationColumn(
            property.getIri(),
            column.getColumnPath(),
            new Join(
                join.getStatus(),
                target,
                join.getOn().stream()
                    .map(pair -> new ColumnPair(pair.getChild(), pair.getParent()))
                    .toList(),
                objects)));
  }

  /** A class is in the range of a relation when it is named there or sits below a named class. */
  private static boolean inRange(
      final Facts facts, final OntologyProperty relation, final URI iri) {
    final List<URI> range = listOrEmpty(relation.getRange());
    if (range.isEmpty()) {
      return true;
    }
    final Set<String> above =
        OntologyClassHierarchy.reachable(facts.parents(), Set.of(iri.toString()));
    return range.stream().map(URI::toString).anyMatch(above::contains);
  }

  /**
   * The filter as a statement would parse it now, or why it no longer applies. The reason names
   * the table and the column and never a value.
   */
  static RowFilterState filterState(final Table table, final OntologyRowFilter filter) {
    if (filter == null) {
      return null;
    }
    final var column = OntologyBindingRules.resolveColumn(table, filter.getColumn());
    if (column == null) {
      return new Broken(String.format(FILTER_COLUMN_GONE, table.getFullyQualifiedName()));
    }
    try {
      return new Applies(TypedValues.rowFilter(column, filter));
    } catch (final BadRequestException unparsed) {
      return new Broken(
          String.format(
              FILTER_VALUE_UNPARSED,
              table.getFullyQualifiedName(),
              String.join(".", filter.getColumn())));
    }
  }
}
