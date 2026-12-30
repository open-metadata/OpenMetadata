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

import static org.openmetadata.service.ontology.OntologyMappingShapes.identity;
import static org.openmetadata.service.ontology.OntologyMappingShapes.integer;
import static org.openmetadata.service.ontology.OntologyMappingShapes.joined;
import static org.openmetadata.service.ontology.OntologyMappingShapes.relation;
import static org.openmetadata.service.ontology.OntologyMappingShapes.table;
import static org.openmetadata.service.ontology.OntologyMappingShapes.text;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.entity.data.OntologyShape;
import org.openmetadata.schema.type.ColumnConstraint;
import org.openmetadata.schema.type.OntologyJoinStatus;
import org.openmetadata.schema.type.OntologyLiteral;
import org.openmetadata.schema.type.OntologyRowFilterOperator;
import org.openmetadata.schema.type.OntologyShapeConstraint;
import org.openmetadata.schema.type.OntologyShapeSeverity;
import org.openmetadata.schema.type.OntologyShapeValue;
import org.openmetadata.schema.type.TableConstraint;
import org.openmetadata.schema.type.TableConstraint.ConstraintType;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.BindingRow;
import org.openmetadata.service.ontology.OntologyMappingReader.Bindings;
import org.openmetadata.service.ontology.OntologyMappingShapes.BindingSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.ColumnBindingSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.FilterSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.JoinSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.Shape;
import org.openmetadata.service.ontology.OntologyPartOutcome.Check;
import org.openmetadata.service.ontology.OntologyPartOutcome.TableCheck;
import org.openmetadata.service.ontology.OntologyRecordMapping.MappedTable;
import org.openmetadata.service.ontology.OntologyShapeCheckCompiler.CompiledConstraint;
import org.openmetadata.service.ontology.OntologyShapeCheckCompiler.CompiledPart;
import org.openmetadata.service.ontology.OntologyShapeCheckFacts.Subject;
import org.openmetadata.service.ontology.OntologyShapeCheckFacts.Target;

/**
 * One mapping shape as the shape check compile reads it. A test declares a key, binds a relation
 * on its inverse or shares a table with a subclass, then asks what one constraint compiles to.
 */
final class OntologyShapeCheckModel {
  static final String CONSTRAINT_ID = "c1";

  /** A shipment names its account with two columns, the two-column key of the account table. */
  static final Shape TWO_COLUMN_RELATION =
      new Shape(
          "twoColumnRelation",
          List.of(
              table("shipments", List.of(integer("id"), text("tenant"), integer("customer"))),
              table(
                  "crm_customers",
                  List.of(text("tenant_id"), integer("customer_id"), text("name")))),
          List.of("Shipment", "Account"),
          List.of(relation("shippedTo", "Shipment", "Account")),
          List.of(
              identity(
                  "Shipment",
                  "shipments",
                  List.of("id"),
                  null,
                  new ColumnBindingSpec(
                      "shippedTo",
                      "tenant",
                      new JoinSpec(
                          "crm_customers",
                          OntologyJoinStatus.CONFIRMED,
                          List.of("tenant", "customer"),
                          List.of("tenant_id", "customer_id")))),
              identity("Account", "crm_customers", List.of("tenant_id", "customer_id"), null)),
          List.of());

  /** A membership is held by a person, and people share a filtered table with other parties. */
  static final Shape FILTERED_TARGET =
      new Shape(
          "filteredTarget",
          List.of(
              table("parties", List.of(integer("id"), text("kind"), text("name"))),
              table("memberships", List.of(integer("id"), integer("party_id")))),
          List.of("Membership", "Person"),
          List.of(relation("heldBy", "Membership", "Person")),
          List.of(
              identity(
                  "Person",
                  "parties",
                  List.of("id"),
                  new FilterSpec("kind", OntologyRowFilterOperator.EQUALS, "person")),
              identity(
                  "Membership",
                  "memberships",
                  List.of("id"),
                  null,
                  joined("heldBy", "party_id", "parties", "id"))),
          List.of());

  private final Shape shape;
  private final OntologyMappingShapeModel mapping;
  private final Set<String> boundOnInverse = new HashSet<>();
  private final Set<String> sharedWithSubclass = new HashSet<>();

  OntologyShapeCheckModel(final Shape shape, final String serviceType) {
    this(shape, serviceType, shape.bindings());
  }

  OntologyShapeCheckModel(
      final Shape shape, final String serviceType, final List<BindingSpec> bindings) {
    this.shape = shape;
    this.mapping = new OntologyMappingShapeModel(shape, serviceType, bindings);
  }

  static OntologyShapeValue literal(final String value) {
    return new OntologyShapeValue().withLiteral(limit(value));
  }

  static List<OntologyShapeValue> literals(final String... values) {
    return List.of(values).stream().map(OntologyShapeCheckModel::literal).toList();
  }

  /** A literal with no datatype, as a bound of a range or a member of a list. */
  static OntologyLiteral limit(final String value) {
    return new OntologyLiteral().withValue(value);
  }

  /** The tables and binding rows under the facts. A test changes a table through it. */
  OntologyMappingShapeModel mapping() {
    return mapping;
  }

  /** The catalog declares a primary key of the table on these columns. */
  OntologyShapeCheckModel primaryKey(final String table, final String... columns) {
    return declare(table, ConstraintType.PRIMARY_KEY, columns);
  }

  /** The catalog declares a unique key of the table on these columns. */
  OntologyShapeCheckModel uniqueKey(final String table, final String... columns) {
    return declare(table, ConstraintType.UNIQUE, columns);
  }

  private OntologyShapeCheckModel declare(
      final String table, final ConstraintType type, final String... columns) {
    mapping
        .table(table)
        .setTableConstraints(
            List.of(new TableConstraint().withConstraintType(type).withColumns(List.of(columns))));
    return this;
  }

  /** The catalog says the column never holds a null. */
  OntologyShapeCheckModel notNull(final String table, final String column) {
    mapping.table(table).getColumns().stream()
        .filter(candidate -> candidate.getName().equals(column))
        .forEach(candidate -> candidate.setConstraint(ColumnConstraint.NOT_NULL));
    return this;
  }

  /** Another class binds the inverse of the relation. */
  OntologyShapeCheckModel bindOnInverse(final String relation) {
    boundOnInverse.add(relation);
    return this;
  }

  /** A subclass of the class has its identity table on the identity table of the class. */
  OntologyShapeCheckModel shareTableWithSubclass(final String type) {
    sharedWithSubclass.add(type);
    return this;
  }

  /** A constraint on one property of the shape, ready for the parts a test states. */
  OntologyShapeConstraint on(final String property) {
    return new OntologyShapeConstraint().withId(CONSTRAINT_ID).withPath(shape.iri(property));
  }

  OntologyShapeCheckFacts facts(final String type) {
    final Bindings bindings = mapping.bindings();
    return new OntologyShapeCheckFacts(
        new Subject(mapping.id(type), mapping.iri(type), tables(type, bindings)),
        mapping.properties().values().stream()
            .collect(Collectors.toMap(OntologyProperty::getIri, Function.identity())),
        targets(bindings),
        boundOnInverse.stream().map(mapping::id).collect(Collectors.toSet()),
        revisions());
  }

  /** The binding revision of each class: its position in the shape, from 1. */
  private Map<UUID, Long> revisions() {
    final Map<UUID, Long> revisions = new HashMap<>();
    for (int index = 0; index < shape.classes().size(); index++) {
      revisions.put(mapping.id(shape.classes().get(index)), index + 1L);
    }
    return revisions;
  }

  /** The tables of a class that exist: its identity table, then the others in binding order. */
  private List<MappedTable> tables(final String type, final Bindings bindings) {
    final List<BindingRow> rows = new ArrayList<>();
    final BindingRow identity = bindings.identity().get(mapping.id(type));
    if (identity != null) {
      rows.add(identity);
    }
    rows.addAll(bindings.contributing().getOrDefault(mapping.id(type), List.of()));
    final Set<UUID> live = mapping.catalog().live();
    return rows.stream().filter(row -> live.contains(row.assetId())).map(this::mapped).toList();
  }

  /** The model names each binding row after its table, so the row says which table it binds. */
  private MappedTable mapped(final BindingRow row) {
    return new MappedTable(mapping.table(row.assetFqnHash()), row);
  }

  private Map<URI, Target> targets(final Bindings bindings) {
    final Set<UUID> live = mapping.catalog().live();
    final Map<URI, Target> targets = new HashMap<>();
    for (final String type : shape.classes()) {
      final BindingRow identity = bindings.identity().get(mapping.id(type));
      final boolean held = identity != null && live.contains(identity.assetId());
      targets.put(
          mapping.iri(type),
          new Target(
              mapping.id(type), held ? mapped(identity) : null, sharedWithSubclass.contains(type)));
    }
    return targets;
  }

  /** The shape named {@code shape} that targets the class and holds these constraints. */
  OntologyShape targeting(final String type, final OntologyShapeConstraint... constraints) {
    return new OntologyShape()
        .withId(mapping.id("shape"))
        .withName("shape")
        .withSeverity(OntologyShapeSeverity.VIOLATION)
        .withTargetConcept(mapping.iri(type))
        .withConstraints(List.of(constraints));
  }

  /** The shape that holds only {@code constraint}, compiled for the class. */
  CompiledConstraint compile(final String type, final OntologyShapeConstraint constraint) {
    return OntologyShapeCheckCompiler.compile(facts(type), List.of(targeting(type, constraint)))
        .getFirst()
        .constraints()
        .getFirst();
  }

  /** The answers of the parts of one constraint, in part order. */
  List<OntologyPartOutcome> answers(final String type, final OntologyShapeConstraint constraint) {
    return compile(type, constraint).parts().stream().map(CompiledPart::outcome).toList();
  }

  /** The answer of a constraint that states one part and gets one answer. */
  OntologyPartOutcome answer(final String type, final OntologyShapeConstraint constraint) {
    final List<OntologyPartOutcome> answers = answers(type, constraint);
    if (answers.size() != 1) {
      throw new AssertionError("Expected one answer and got " + answers);
    }
    return answers.getFirst();
  }

  /** The one test of a constraint that states one part and is checked on one table. */
  TableCheck check(final String type, final OntologyShapeConstraint constraint) {
    if (answer(type, constraint) instanceof Check found && found.checks().size() == 1) {
      return found.checks().getFirst();
    }
    throw new AssertionError("Expected one check and got " + answer(type, constraint));
  }
}
