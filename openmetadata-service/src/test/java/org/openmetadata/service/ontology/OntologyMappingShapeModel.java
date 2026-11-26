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

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.data.OntologyStatementDirection;
import org.openmetadata.schema.api.data.OntologyStatementMeasure;
import org.openmetadata.schema.api.services.CreateDatabaseService.DatabaseServiceType;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.OntologyBindingAssetType;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.OntologyColumnBinding;
import org.openmetadata.schema.type.OntologyColumnJoin;
import org.openmetadata.schema.type.OntologyJoinColumnPair;
import org.openmetadata.schema.type.OntologyRowFilter;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.BindingRow;
import org.openmetadata.service.ontology.OntologyConceptSqlGenerator.RecordStatement;
import org.openmetadata.service.ontology.OntologyMappingReader.Bindings;
import org.openmetadata.service.ontology.OntologyMappingReader.Tables;
import org.openmetadata.service.ontology.OntologyMappingShapes.Ask;
import org.openmetadata.service.ontology.OntologyMappingShapes.BindingSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.ColumnBindingSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.PropertySpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.Shape;
import org.openmetadata.service.ontology.OntologyMappingShapes.TableSpec;
import org.openmetadata.service.ontology.OntologyRecordMapping.MappedClass;
import org.openmetadata.service.ontology.OntologyRecordMapping.MappedTable;
import org.openmetadata.service.ontology.OntologyRelationPath.End;
import org.openmetadata.service.ontology.OntologyRelationPath.Ends;

/**
 * One mapping shape as the generator reads it: its tables on a service of one type, its binding
 * rows and its properties. A test hides a table or removes it to see what the generator does then.
 */
final class OntologyMappingShapeModel {
  static final String SCHEMA = "warehouse.sales." + OntologyMappingShapes.GOLDEN_SCHEMA;
  private final Shape shape;
  private final String serviceType;
  private final Set<String> hidden = new HashSet<>();
  private final Set<String> deleted = new HashSet<>();
  private final Set<String> omitted = new HashSet<>();
  private final Map<String, Table> tables = new HashMap<>();
  private final List<BindingSpec> bindings;

  OntologyMappingShapeModel(final Shape shape, final String serviceType) {
    this(shape, serviceType, shape.bindings());
  }

  /** The shape with other bindings than its own, to see what a changed mapping gives. */
  OntologyMappingShapeModel(
      final Shape shape, final String serviceType, final List<BindingSpec> bindings) {
    this.shape = shape;
    this.serviceType = serviceType;
    this.bindings = bindings;
  }

  /** The reader may not view the table. */
  OntologyMappingShapeModel hide(final String table) {
    hidden.add(table);
    return this;
  }

  /** The table no longer exists, though a binding row still names it. */
  OntologyMappingShapeModel delete(final String table) {
    deleted.add(table);
    return this;
  }

  /** The version the statement reads lacks the property, or the reader may not view it. */
  OntologyMappingShapeModel omit(final String property) {
    omitted.add(property);
    return this;
  }

  /** The table as the catalog holds it. A test changes its columns to see what follows. */
  Table table(final String name) {
    return tables.computeIfAbsent(name, this::newTable);
  }

  UUID id(final String term) {
    return UUID.nameUUIDFromBytes((shape.name() + "/" + term).getBytes(StandardCharsets.UTF_8));
  }

  URI iri(final String term) {
    return shape.iri(term);
  }

  /** The statement as a person reads it. */
  static String sql(final RecordStatement statement) {
    return statement.family().finish(statement.text()).sql();
  }

  /** The column plan of a statement, one line for each result column. */
  static List<String> plan(final RecordStatement statement) {
    return OntologyMappingShapes.columnPlan(statement.columns());
  }

  /** The names of the tables a statement reads, in join order. */
  static List<String> read(final RecordStatement statement) {
    return statement.read().stream().map(table -> table.table().getName()).toList();
  }

  RecordStatement statement(final Ask ask) {
    return switch (ask.kind()) {
      case FIND -> OntologyConceptSqlGenerator.find(mapped(ask.type()), ask.matchText());
      case OPEN -> OntologyConceptSqlGenerator.open(
          mapped(ask.type()), contributing(ask.type()), ask.key());
      case EXPAND -> OntologyConceptSqlGenerator.expand(
          path(ask.type(), ask.relation(), ask.direction()), ask.key(), ask.after());
      case AGGREGATE -> aggregate(ask);
    };
  }

  private RecordStatement aggregate(final Ask ask) {
    if (ask.relation() == null) {
      return OntologyConceptSqlGenerator.count(mapped(ask.type()));
    }
    final OntologyRelationPath path = path(ask.type(), ask.relation(), ask.direction());
    return ask.measure() == OntologyStatementMeasure.LINK_COUNT
        ? OntologyConceptSqlGenerator.links(path)
        : OntologyConceptSqlGenerator.top(path);
  }

  MappedClass mapped(final String type) {
    return new MappedClass(
        id(type),
        iri(type),
        OntologyMappingReader.identity(iri(type), bindings().identity().get(id(type)), catalog()),
        properties());
  }

  /** The contributing tables of a class that exist and that the reader may view. */
  List<MappedTable> contributing(final String type) {
    final Tables catalog = catalog();
    return OntologyMappingReader.contributing(
            iri(type), bindings().contributing().get(id(type)), catalog)
        .stream()
        .filter(catalog::shows)
        .map(catalog::mapped)
        .toList();
  }

  OntologyRelationPath path(
      final String type, final String relation, final OntologyStatementDirection direction) {
    final PropertySpec spec = shape.property(relation);
    final boolean forward = direction == OntologyStatementDirection.FORWARD;
    final String related = forward ? spec.range() : spec.domain();
    final MappedClass start = mapped(type);
    final MappedClass end = mapped(related);
    final Ends ends =
        new Ends(
            id(relation),
            iri(relation),
            new End(id(spec.domain()), iri(spec.domain())),
            new End(id(spec.range()), iri(spec.range())));
    return OntologyRelationPath.of(
        properties().get(id(relation)),
        direction,
        start,
        end,
        OntologyMappingReader.join(ends, bindings(), catalog()));
  }

  Bindings bindings() {
    final Map<UUID, BindingRow> identity = new HashMap<>();
    final Map<UUID, List<BindingRow>> contributing = new HashMap<>();
    shape.classes().forEach(type -> contributing.put(id(type), new ArrayList<>()));
    for (final BindingSpec spec : bindings) {
      if (spec.role() == OntologyBindingRole.IDENTITY) {
        identity.put(id(spec.type()), row(spec));
      } else {
        contributing.get(id(spec.type())).add(row(spec));
      }
    }
    return new Bindings(Map.of(), identity, contributing);
  }

  Tables catalog() {
    final Map<UUID, EntityInterface<?>> viewable = new HashMap<>();
    final Set<UUID> live = new HashSet<>();
    for (final TableSpec spec : shape.tables()) {
      if (!deleted.contains(spec.name())) {
        live.add(id(spec.name()));
      }
      if (!deleted.contains(spec.name()) && !hidden.contains(spec.name())) {
        viewable.put(id(spec.name()), table(spec.name()));
      }
    }
    return new Tables(live, viewable);
  }

  Map<UUID, OntologyProperty> properties() {
    return shape.properties().stream()
        .filter(spec -> !omitted.contains(spec.name()))
        .map(
            spec ->
                new OntologyProperty()
                    .withId(id(spec.name()))
                    .withName(spec.name())
                    .withIri(iri(spec.name()))
                    .withKind(spec.kind())
                    .withIsDisplayName(spec.displayName()))
        .collect(Collectors.toMap(OntologyProperty::getId, Function.identity()));
  }

  private Table newTable(final String name) {
    return new Table()
        .withId(id(name))
        .withName(name)
        .withFullyQualifiedName(SCHEMA + "." + name)
        .withServiceType(DatabaseServiceType.fromValue(serviceType))
        .withColumns(
            new ArrayList<>(
                shape.table(name).columns().stream()
                    .map(column -> new Column().withName(column.name()).withDataType(column.type()))
                    .toList()));
  }

  private BindingRow row(final BindingSpec spec) {
    return new BindingRow(
        id(spec.type()),
        id(spec.table()),
        OntologyBindingAssetType.TABLE,
        spec.table(),
        spec.columns().stream().map(this::column).toList(),
        spec.role(),
        spec.key().stream().map(List::of).toList(),
        spec.filter() == null
            ? null
            : new OntologyRowFilter()
                .withColumn(List.of(spec.filter().column()))
                .withOperator(spec.filter().operator())
                .withValue(spec.filter().value()));
  }

  private OntologyColumnBinding column(final ColumnBindingSpec spec) {
    final OntologyColumnBinding binding =
        new OntologyColumnBinding()
            .withPropertyId(id(spec.property()))
            .withColumnPath(List.of(spec.column()));
    return spec.join() == null
        ? binding
        : binding.withJoin(
            new OntologyColumnJoin()
                .withTargetAssetId(id(spec.join().target()))
                .withStatus(spec.join().status())
                .withOn(
                    IntStream.range(0, spec.join().child().size())
                        .mapToObj(
                            pair ->
                                new OntologyJoinColumnPair()
                                    .withChild(List.of(spec.join().child().get(pair)))
                                    .withParent(List.of(spec.join().parent().get(pair))))
                        .toList()));
  }
}
