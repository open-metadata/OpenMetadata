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
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.apache.commons.codec.digest.DigestUtils;
import org.openmetadata.schema.api.data.OntologyCheckedConstraint;
import org.openmetadata.schema.api.data.OntologyCheckedPart;
import org.openmetadata.schema.api.data.OntologyCheckedShape;
import org.openmetadata.schema.api.data.OntologyShapeCheck;
import org.openmetadata.schema.api.data.OntologyShapeCheckBinding;
import org.openmetadata.schema.api.data.OntologyShapeCheckOutcome;
import org.openmetadata.schema.api.data.OntologyShapePart;
import org.openmetadata.schema.entity.data.OntologyShape;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.tests.TestCaseParameterValue;
import org.openmetadata.schema.type.OntologyShapeConstraint;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.BindingRow;
import org.openmetadata.service.ontology.OntologyPartOutcome.Check;
import org.openmetadata.service.ontology.OntologyPartOutcome.HeldByMapping;
import org.openmetadata.service.ontology.OntologyPartOutcome.NotEnforceable;
import org.openmetadata.service.ontology.OntologyPartOutcome.NotMapped;
import org.openmetadata.service.ontology.OntologyPartOutcome.TableCheck;
import org.openmetadata.service.ontology.OntologyShapeCheckCompiler.CompiledConstraint;
import org.openmetadata.service.ontology.OntologyShapeCheckCompiler.CompiledPart;
import org.openmetadata.service.ontology.OntologyShapeCheckCompiler.CompiledShape;
import org.openmetadata.service.ontology.OntologyShapeCheckSql.Statements;
import org.openmetadata.service.ontology.sql.SqlEngineFamily;
import org.openmetadata.service.resources.feeds.MessageParser.EntityLink;

/**
 * Writes the answer a caller gets from what the shape check compile settled
 * (ADR:2026-11-23-a-shape-check-is-exact-or-it-is-not-offered). The compile is the same for every
 * caller. What a caller may not view is masked here, in one step after it. A constraint that rests
 * on a table the caller may not view answers {@code hidden} for each part it states, and says
 * nothing else about it. A constraint about a property the caller may not view answers the same,
 * and does not name the property either. So does a constraint whose {@code class} part names a
 * class the caller may not view, which keeps its path because the caller may view the property.
 */
final class OntologyShapeCheckAnswer {
  /** The table test that runs a statement written for the check. */
  static final String CUSTOM_SQL = "tableCustomSQLQuery";

  static final String SQL_EXPRESSION = "sqlExpression";
  static final String STRATEGY = "strategy";
  static final String OPERATOR = "operator";
  static final String THRESHOLD = "threshold";

  /** The statement returns one number, and the test passes when that number is at most zero. */
  private static final String COUNT = "COUNT";

  private static final String AT_MOST = "<=";
  private static final String NO_VIOLATION = "0";

  /** No id, part name or column name holds a control character, so these two part them. */
  private static final String FIELD_SEPARATOR = "\u001f";

  private static final String PATH_SEPARATOR = "\u001e";

  private final OntologyShapeCheckFacts facts;
  private final Hidden hidden;

  private OntologyShapeCheckAnswer(final OntologyShapeCheckFacts facts, final Hidden hidden) {
    this.facts = facts;
    this.hidden = hidden;
  }

  /**
   * What the caller may not view of what an answer rests on.
   *
   * @param tables the ids of the tables that exist and that the caller may not view
   * @param paths the IRIs of the properties of the constraints that the caller may not view
   * @param classes the IRIs of the classes that the {@code class} parts name and that the caller may
   *     not view
   */
  record Hidden(Set<UUID> tables, Set<URI> paths, Set<URI> classes) {}

  /** One generated check with the shape, the constraint and the part it comes from. */
  record Generated(
      OntologyShape shape, String constraintId, OntologyShapePart part, OntologyShapeCheck check) {}

  /**
   * Every check of the compile, for no caller: nothing is masked. A caller's answer is a view of
   * this list, and a step that creates tests reads this one, so it never reads a hidden check as
   * absent.
   */
  static List<Generated> generated(
      final OntologyShapeCheckFacts facts, final List<OntologyShape> shapes) {
    final OntologyShapeCheckAnswer answer =
        new OntologyShapeCheckAnswer(facts, new Hidden(Set.of(), Set.of(), Set.of()));
    final List<Generated> found = new ArrayList<>();
    for (final CompiledShape shape : OntologyShapeCheckCompiler.compile(facts, shapes)) {
      for (final CompiledConstraint constraint : shape.constraints()) {
        for (final CompiledPart part : constraint.parts()) {
          if (part.outcome() instanceof Check checks) {
            final Named named =
                new Named(shape.shape().getId(), constraint.constraint().getId(), part.part());
            for (final TableCheck test : checks.checks()) {
              found.add(
                  new Generated(
                      shape.shape(),
                      named.constraintId(),
                      named.part(),
                      answer.check(named, test)));
            }
          }
        }
      }
    }
    return List.copyOf(found);
  }

  /** The part of one constraint of one shape that a test checks. */
  private record Named(UUID shapeId, String constraintId, OntologyShapePart part) {}

  /** The answer for each shape, with what the caller may not view masked. */
  static List<OntologyCheckedShape> shapes(
      final OntologyShapeCheckFacts facts, final List<OntologyShape> shapes, final Hidden hidden) {
    final OntologyShapeCheckAnswer answer = new OntologyShapeCheckAnswer(facts, hidden);
    return OntologyShapeCheckCompiler.compile(facts, shapes).stream().map(answer::shape).toList();
  }

  private OntologyCheckedShape shape(final CompiledShape compiled) {
    final OntologyShape shape = compiled.shape();
    return new OntologyCheckedShape()
        .withId(shape.getId())
        .withName(shape.getName())
        .withSeverity(shape.getSeverity())
        .withConstraints(
            compiled.constraints().stream()
                .map(constraint -> constraint(shape.getId(), constraint))
                .toList());
  }

  private OntologyCheckedConstraint constraint(final UUID shapeId, final CompiledConstraint found) {
    final String id = found.constraint().getId();
    final URI path = found.constraint().getPath();
    final boolean aboutHiddenProperty = hidden.paths().contains(path);
    final boolean masked =
        aboutHiddenProperty
            || namesHiddenClass(found.constraint())
            || found.rests().stream().anyMatch(hidden.tables()::contains);
    return new OntologyCheckedConstraint()
        .withId(id)
        .withPath(aboutHiddenProperty ? null : path)
        .withParts(
            masked
                ? masked(found.parts())
                : found.parts().stream()
                    .map(part -> part(new Named(shapeId, id, part.part()), part.outcome()))
                    .toList());
  }

  private boolean namesHiddenClass(final OntologyShapeConstraint constraint) {
    return constraint.getClassIri() != null && hidden.classes().contains(constraint.getClassIri());
  }

  /** One entry for each part, so the number of answers the tables gave is not told either. */
  private static List<OntologyCheckedPart> masked(final List<CompiledPart> parts) {
    return parts.stream()
        .map(CompiledPart::part)
        .distinct()
        .map(part -> entry(part, OntologyShapeCheckOutcome.HIDDEN))
        .toList();
  }

  private OntologyCheckedPart part(final Named named, final OntologyPartOutcome outcome) {
    return switch (outcome) {
      case Check check -> entry(named.part(), OntologyShapeCheckOutcome.CHECK)
          .withChecks(check.checks().stream().map(test -> check(named, test)).toList());
      case HeldByMapping held -> entry(named.part(), OntologyShapeCheckOutcome.HELD_BY_MAPPING);
      case NotMapped none -> entry(named.part(), OntologyShapeCheckOutcome.NOT_MAPPED);
      case NotEnforceable refused -> entry(named.part(), OntologyShapeCheckOutcome.NOT_ENFORCEABLE)
          .withReason(refused.reason());
    };
  }

  private static OntologyCheckedPart entry(
      final OntologyShapePart part, final OntologyShapeCheckOutcome outcome) {
    return new OntologyCheckedPart().withPart(part).withOutcome(outcome);
  }

  /**
   * One test as a request to create a test case takes it. Both statements are finished by the
   * engine family of the table. The test runs the count in the form with every colon escaped,
   * because the runner reads {@code :name} as a parameter. The list of keys is the form a person
   * reads.
   */
  private OntologyShapeCheck check(final Named named, final TableCheck found) {
    final Table table = found.place().holder().table();
    final Statements statements = OntologyShapeCheckSql.write(found.probe());
    final SqlEngineFamily family = found.probe().reach().family();
    return new OntologyShapeCheck()
        .withIdentity(identity(named, found))
        .withTable(table.getEntityReference())
        .withColumns(found.columns())
        .withTestDefinition(CUSTOM_SQL)
        .withEntityLink(new EntityLink(Entity.TABLE, table.getFullyQualifiedName()).getLinkString())
        .withParameterValues(
            List.of(
                parameter(SQL_EXPRESSION, family.finish(statements.count()).escapedSql()),
                parameter(STRATEGY, COUNT),
                parameter(OPERATOR, AT_MOST),
                parameter(THRESHOLD, NO_VIOLATION)))
        .withInspectionQuery(family.finish(statements.keys()).sql())
        .withReadBindings(found.read().stream().map(this::read).toList());
  }

  private static TestCaseParameterValue parameter(final String name, final String value) {
    return new TestCaseParameterValue().withName(name).withValue(value);
  }

  /**
   * The name of a check. It holds no value of the constraint, so a changed bound keeps the name,
   * and it holds the bound column, so two columns of one table are two checks.
   */
  private String identity(final Named named, final TableCheck found) {
    return DigestUtils.sha256Hex(
        String.join(
            FIELD_SEPARATOR,
            named.shapeId().toString(),
            named.constraintId(),
            named.part().value(),
            facts.subject().id().toString(),
            found.place().holder().row().assetId().toString(),
            String.join(PATH_SEPARATOR, found.place().binding().getColumnPath())));
  }

  private OntologyShapeCheckBinding read(final BindingRow row) {
    return new OntologyShapeCheckBinding()
        .withConceptId(row.conceptId())
        .withAssetId(row.assetId())
        .withRevision(facts.revisions().get(row.conceptId()));
  }
}
