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

import static org.openmetadata.service.ontology.OntologyMappingShapes.COLUMN_RELATION;
import static org.openmetadata.service.ontology.OntologyMappingShapes.COMPOSITE_KEY;
import static org.openmetadata.service.ontology.OntologyMappingShapes.FILTERED_IDENTITY;
import static org.openmetadata.service.ontology.OntologyMappingShapes.LINK_TABLE;
import static org.openmetadata.service.ontology.OntologyMappingShapes.REPEATED_CONTRIBUTION;
import static org.openmetadata.service.ontology.OntologyMappingShapes.UNFILTERED_IDENTITY;
import static org.openmetadata.service.ontology.OntologyShapeCheckModel.limit;
import static org.openmetadata.service.ontology.OntologyShapeCheckModel.literals;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.openmetadata.schema.api.data.OntologyCheckedShape;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.entity.data.OntologyShape;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.OntologyShapeConstraint;
import org.openmetadata.service.ontology.OntologyMappingShapes.Shape;
import org.openmetadata.service.ontology.OntologyShapeCheckAnswer.Hidden;
import org.openmetadata.service.ontology.OntologyShapeCheckSql.Statements;
import org.openmetadata.service.ontology.sql.SqlEngineFamily;

/**
 * The golden SQL of the generated shape checks: one file for each engine family, mapping shape
 * and part that compiles to a query there. {@link OntologyShapeCheckGoldenWriter} writes a file
 * that does not exist yet, and {@link OntologyShapeCheckGoldenTest} only reads them.
 */
final class OntologyShapeCheckGoldens {
  static final String DIRECTORY = "ontology/shape-checks";

  /** A wildcard, an escaped dot that is no wildcard, an escaped backslash, and a colon and a quote that a string writes. */
  private static final String PATTERN = "^[A-Z][a-z0-9]+.(:|\\.|'|\\\\)*[^ ]{2,}$";

  private OntologyShapeCheckGoldens() {}

  /**
   * One part of a constraint on one property of a class of a shape.
   *
   * @param part the name of the part, as the file name holds it
   * @param states what the constraint states for that part
   */
  record Asked(
      Shape shape,
      String type,
      String property,
      String part,
      UnaryOperator<OntologyShapeConstraint> states) {
    String name() {
      return shape.name() + "-" + property + "-" + part;
    }
  }

  /** One part as one engine family checks it. */
  record Golden(SqlEngineFamily family, Asked asked) {
    /** The path of the file under the test resources. */
    String resource() {
      return String.format(
          "%s/%s/%s.sql", DIRECTORY, family.name().toLowerCase(Locale.ROOT), asked.name());
    }

    private OntologyShapeCheckModel model() {
      return new OntologyShapeCheckModel(
          asked.shape(), OntologyStatementGoldens.SERVICE_TYPES.get(family));
    }

    OntologyPartOutcome answer() {
      final OntologyShapeCheckModel model = model();
      return model.answer(asked.type(), asked.states().apply(model.on(asked.property())));
    }

    /**
     * The answer for the shape of this part, when {@code text} is every name and description that
     * a person gives the shape and each property, and the display name and the description of each
     * table and column. The names of a table and of a column stay, because a statement is written
     * with them.
     */
    OntologyCheckedShape checkedWhereEveryTermHolds(final String text) {
      final OntologyShapeCheckModel model = model();
      asked.shape().tables().forEach(spec -> describe(model.mapping().table(spec.name()), text));
      final OntologyShapeCheckFacts facts = model.facts(asked.type());
      facts.properties().values().forEach(property -> describe(property, text));
      final OntologyShape shape =
          model
              .targeting(asked.type(), asked.states().apply(model.on(asked.property())))
              .withName(text)
              .withDisplayName(text)
              .withDescription(text)
              .withFullyQualifiedName(text);
      return OntologyShapeCheckAnswer.shapes(
              facts, List.of(shape), new Hidden(Set.of(), Set.of(), Set.of()))
          .getFirst();
    }

    boolean isGenerated() {
      return answer() instanceof OntologyPartOutcome.Check;
    }

    /** The text of the file: the count query for a person to read, and a line break. */
    String text() {
      return family.finish(statements().count()).sql() + "\n";
    }

    /** The query that lists the keys of the records in violation. */
    String keys() {
      return family.finish(statements().keys()).sql();
    }

    private Statements statements() {
      final OntologyPartOutcome.Check check = (OntologyPartOutcome.Check) answer();
      return OntologyShapeCheckSql.write(check.checks().getFirst().probe());
    }

    @Override
    public String toString() {
      return resource();
    }
  }

  /** Every part of every shape on every family, whether or not it compiles to a query there. */
  static List<Golden> asked() {
    final List<Golden> goldens = new ArrayList<>();
    for (final SqlEngineFamily family : OntologyStatementGoldens.SERVICE_TYPES.keySet()) {
      parts().forEach(asked -> goldens.add(new Golden(family, asked)));
    }
    return goldens;
  }

  /** The parts that compile to a query, each of which has a golden file. */
  static List<Golden> all() {
    return asked().stream().filter(Golden::isGenerated).toList();
  }

  /** The parts that a query checks, for each of the six mapping shapes. */
  static List<Asked> parts() {
    final List<Asked> parts = new ArrayList<>();
    parts.addAll(valueParts(UNFILTERED_IDENTITY, "Customer", "customerEmail", 1));
    parts.addAll(valueParts(FILTERED_IDENTITY, "Person", "personName", 1));
    parts.addAll(valueParts(COMPOSITE_KEY, "Account", "accountTier", 1));
    parts.addAll(valueParts(REPEATED_CONTRIBUTION, "Customer", "addressCity", 2));
    parts.addAll(relationParts(COLUMN_RELATION, "placedBy", "Customer"));
    parts.add(
        new Asked(
            COLUMN_RELATION,
            "Order",
            "orderTotal",
            "range",
            constraint ->
                constraint.withMinInclusive(limit("0")).withMaxInclusive(limit("100.50"))));
    parts.addAll(relationParts(LINK_TABLE, "contains", "Product"));
    parts.add(
        new Asked(
            LINK_TABLE,
            "Order",
            "itemQuantity",
            "range",
            constraint -> constraint.withMinInclusive(limit("1"))));
    parts.add(
        new Asked(
            LINK_TABLE,
            "Order",
            "orderChannel",
            "in",
            constraint -> constraint.withIn(literals("web", "store"))));
    return List.copyOf(parts);
  }

  private static void describe(final Table table, final String text) {
    table.withDisplayName(text).withDescription(text);
    table.getColumns().forEach(column -> column.withDisplayName(text).withDescription(text));
  }

  private static void describe(final OntologyProperty property, final String text) {
    property
        .withName(text)
        .withDisplayName(text)
        .withDescription(text)
        .withFullyQualifiedName(text)
        .withUnit(text);
  }

  /**
   * The counts, the list and the pattern of a text property. The pattern holds each construct
   * that is written in another way than it is given: a wildcard, and a backslash before a colon,
   * a dot and a quote.
   */
  private static List<Asked> valueParts(
      final Shape shape, final String type, final String property, final int count) {
    return List.of(
        new Asked(shape, type, property, "minCount", constraint -> constraint.withMinCount(count)),
        new Asked(shape, type, property, "maxCount", constraint -> constraint.withMaxCount(count)),
        new Asked(shape, type, property, "in", constraint -> constraint.withIn(literals("a", "b"))),
        new Asked(shape, type, property, "pattern", constraint -> constraint.withPattern(PATTERN)));
  }

  /** The counts of a relation of the order class, and the class its values must be records of. */
  private static List<Asked> relationParts(
      final Shape shape, final String relation, final String target) {
    final String type = "Order";
    return List.of(
        new Asked(shape, type, relation, "minCount", constraint -> constraint.withMinCount(1)),
        new Asked(shape, type, relation, "maxCount", constraint -> constraint.withMaxCount(1)),
        new Asked(
            shape,
            type,
            relation,
            "class",
            constraint -> constraint.withClassIri(shape.iri(target))));
  }
}
