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
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import org.openmetadata.schema.entity.data.OntologyShape;
import org.openmetadata.schema.type.OntologyProfileViolation;
import org.openmetadata.schema.type.OntologyProfileViolationCode;
import org.openmetadata.schema.type.OntologyProfileViolationSeverity;
import org.openmetadata.schema.type.OntologyShapeConstraint;
import org.openmetadata.schema.type.OntologyShapeValue;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.exception.BadRequestException;

/**
 * The checks a shape passes on its own, without the ontology it belongs to: identity of its
 * constraints, the supported constraint set, and values that cannot be satisfied. Whether the
 * classes and properties it names exist is a question for a release.
 */
public final class OntologyShapeRules {
  /** Constraints one shape holds; a class with more is described by several shapes. */
  public static final int MAX_CONSTRAINTS = 200;

  private static final Pattern CONSTRAINT_ID = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9_.-]{0,63}$");

  private OntologyShapeRules() {}

  public static List<OntologyProfileViolation> validate(final OntologyShape shape) {
    final List<OntologyProfileViolation> findings = new ArrayList<>();
    requireAbsolute(findings, shape.getTargetConcept(), "/targetConcept");
    final Set<String> ids = new HashSet<>();
    final List<OntologyShapeConstraint> constraints = listOrEmpty(shape.getConstraints());
    if (constraints.size() > MAX_CONSTRAINTS) {
      add(
          findings,
          OntologyProfileViolationCode.SHAPE_INVALID_CONSTRAINT,
          "/constraints",
          "A shape holds at most " + MAX_CONSTRAINTS + " constraints: " + constraints.size());
      return findings;
    }
    for (int index = 0; index < constraints.size(); index++) {
      final OntologyShapeConstraint constraint = constraints.get(index);
      final String path = "/constraints/" + index;
      if (constraint == null) {
        add(findings, OntologyProfileViolationCode.SHAPE_INVALID_CONSTRAINT, path, "Empty entry");
      } else {
        validate(findings, constraint, path, ids);
      }
    }
    return findings;
  }

  /**
   * The checks a save runs. The constraint count is checked first, so the size of a shape that is
   * rejected for its count is never measured.
   */
  public static void requireValid(final OntologyShape shape) {
    final List<OntologyProfileViolation> findings = validate(shape);
    if (!findings.isEmpty()) {
      final OntologyProfileViolation first = findings.getFirst();
      throw new BadRequestException(first.getPath() + ": " + first.getMessage());
    }
    requireWithinMemberSize(shape);
  }

  /** The member limit every other definition meets when it is saved, so capture never meets more. */
  private static void requireWithinMemberSize(final OntologyShape shape) {
    final int bytes = JsonUtils.pojoToJson(shape).getBytes(StandardCharsets.UTF_8).length;
    if (bytes > OntologyReleaseManifest.MAX_MEMBER_BYTES) {
      throw new BadRequestException("An ontology definition exceeds the 1 MiB member limit");
    }
  }

  private static void validate(
      final List<OntologyProfileViolation> findings,
      final OntologyShapeConstraint constraint,
      final String path,
      final Set<String> ids) {
    if (constraint.getId() == null || !CONSTRAINT_ID.matcher(constraint.getId()).matches()) {
      add(
          findings,
          OntologyProfileViolationCode.SHAPE_INVALID_CONSTRAINT,
          path + "/id",
          "A constraint id is 1 to 64 letters, digits, '_', '.' or '-', starting with a letter or digit");
    } else if (!ids.add(constraint.getId())) {
      add(
          findings,
          OntologyProfileViolationCode.SHAPE_INVALID_CONSTRAINT,
          path + "/id",
          "A constraint id is unique within its shape: " + constraint.getId());
    }
    requireAbsolute(findings, constraint.getPath(), path + "/path");
    requireAbsolute(findings, constraint.getClassIri(), path + "/classIri");
    requireAbsolute(findings, constraint.getDatatypeIri(), path + "/datatypeIri");
    if (!carriesAConstraint(constraint)) {
      add(
          findings,
          OntologyProfileViolationCode.SHAPE_INVALID_CONSTRAINT,
          path,
          "A constraint states at least one of minCount, maxCount, classIri, datatypeIri, minInclusive, maxInclusive, in or pattern");
    }
    validateCardinality(findings, constraint, path);
    validateValues(findings, constraint, path);
    validatePattern(findings, constraint, path);
  }

  private static boolean carriesAConstraint(final OntologyShapeConstraint constraint) {
    return constraint.getMinCount() != null
        || constraint.getMaxCount() != null
        || constraint.getClassIri() != null
        || constraint.getDatatypeIri() != null
        || constraint.getMinInclusive() != null
        || constraint.getMaxInclusive() != null
        || constraint.getIn() != null
        || constraint.getPattern() != null;
  }

  private static void validateCardinality(
      final List<OntologyProfileViolation> findings,
      final OntologyShapeConstraint constraint,
      final String path) {
    if (constraint.getMinCount() != null
        && constraint.getMaxCount() != null
        && constraint.getMinCount() > constraint.getMaxCount()) {
      add(
          findings,
          OntologyProfileViolationCode.SHAPE_CARDINALITY_CONFLICT,
          path,
          "minCount "
              + constraint.getMinCount()
              + " is above maxCount "
              + constraint.getMaxCount()
              + ", so no value count satisfies the constraint");
    }
  }

  private static void validateValues(
      final List<OntologyProfileViolation> findings,
      final OntologyShapeConstraint constraint,
      final String path) {
    if (constraint.getIn() == null) {
      return;
    }
    if (constraint.getIn().isEmpty()) {
      add(
          findings,
          OntologyProfileViolationCode.SHAPE_EMPTY_VALUE_LIST,
          path + "/in",
          "An in list names at least one value, or no value satisfies the constraint");
    }
    for (int index = 0; index < constraint.getIn().size(); index++) {
      final OntologyShapeValue value = constraint.getIn().get(index);
      final boolean exactlyOne =
          value != null && (value.getIri() == null) != (value.getLiteral() == null);
      if (!exactlyOne) {
        add(
            findings,
            OntologyProfileViolationCode.SHAPE_INVALID_CONSTRAINT,
            path + "/in/" + index,
            "An in value is exactly one of an iri or a literal");
      } else {
        requireAbsolute(findings, value.getIri(), path + "/in/" + index + "/iri");
      }
    }
  }

  private static void validatePattern(
      final List<OntologyProfileViolation> findings,
      final OntologyShapeConstraint constraint,
      final String path) {
    if (constraint.getPattern() == null) {
      return;
    }
    try {
      Pattern.compile(constraint.getPattern());
    } catch (PatternSyntaxException invalid) {
      add(
          findings,
          OntologyProfileViolationCode.SHAPE_INVALID_CONSTRAINT,
          path + "/pattern",
          "The pattern is not a valid regular expression: " + invalid.getDescription());
    }
  }

  private static void requireAbsolute(
      final List<OntologyProfileViolation> findings, final URI iri, final String path) {
    if (iri != null && !iri.isAbsolute()) {
      add(
          findings,
          OntologyProfileViolationCode.SHAPE_INVALID_CONSTRAINT,
          path,
          "An IRI must be absolute: " + iri);
    }
  }

  private static void add(
      final List<OntologyProfileViolation> findings,
      final OntologyProfileViolationCode code,
      final String path,
      final String message) {
    findings.add(
        new OntologyProfileViolation()
            .withCode(code)
            .withPath(path)
            .withMessage(message)
            .withSeverity(OntologyProfileViolationSeverity.ERROR));
  }
}
