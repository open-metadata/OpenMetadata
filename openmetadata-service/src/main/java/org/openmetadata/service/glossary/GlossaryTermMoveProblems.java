package org.openmetadata.service.glossary;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.openmetadata.schema.api.data.GlossaryTermMoveCheck;
import org.openmetadata.schema.api.data.GlossaryTermMoveProblem;
import org.openmetadata.schema.api.data.GlossaryTermMoveProblem.MoveProblemKind;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;

/**
 * What stops a term and its subtree from moving, per term and property. A value no property covers
 * or a name clash is a 409; a missing required value is a 400. Each group keeps a bounded sample
 * plus a count so the answer and the refusal message stay small however large the subtree is.
 */
final class GlossaryTermMoveProblems {
  static final int SAMPLE_LIMIT = 50;

  private final List<GlossaryTermMoveProblem> conflicts = new ArrayList<>();
  private final List<GlossaryTermMoveProblem> missing = new ArrayList<>();
  private int conflictTotal;
  private int missingTotal;

  void collect(
      final GlossaryTerm term, final List<GlossaryTerm> chain, final Glossary newGlossary) {
    final String fqn = term.getFullyQualifiedName();
    GlossaryTermPropertyRules.clashingNames(term, chain, newGlossary)
        .forEach(name -> addConflict(fqn, name, MoveProblemKind.NameClash));
    GlossaryTermPropertyRules.uncoveredKeys(term, chain, newGlossary)
        .forEach(name -> addConflict(fqn, name, MoveProblemKind.ValueNotCovered));
    GlossaryTermPropertyRules.missingRequired(term, chain, newGlossary)
        .forEach(name -> addMissing(fqn, name));
  }

  boolean isEmpty() {
    return conflictTotal + missingTotal == 0;
  }

  GlossaryTermMoveCheck toCheck() {
    return new GlossaryTermMoveCheck()
        .withProblems(
            Stream.concat(conflicts.stream(), missing.stream()).limit(SAMPLE_LIMIT).toList())
        .withTotal(conflictTotal + missingTotal);
  }

  /** Throws the 409 or 400 for the problems found, naming each property and how to fix it. */
  void throwIfAny(final String rootFqn) {
    if (conflictTotal > 0) {
      throw TermPropertyViolations.conflict(message(rootFqn, conflicts, conflictTotal));
    } else if (missingTotal > 0) {
      throw GlossaryTermPropertyRules.badRequest(message(rootFqn, missing, missingTotal));
    }
  }

  static String message(
      final String rootFqn, final List<GlossaryTermMoveProblem> listed, final int total) {
    final String sentences =
        String.join(" ", listed.stream().map(GlossaryTermMoveProblems::sentence).toList());
    final String more =
        total > listed.size() ? " And %d more.".formatted(total - listed.size()) : "";
    return "Moving '%s' is not possible: %s%s".formatted(rootFqn, sentences, more);
  }

  static String sentence(final GlossaryTermMoveProblem problem) {
    final String term = problem.getTerm();
    final String property = problem.getProperty();
    return switch (problem.getKind()) {
      case ValueNotCovered -> ("'%s' holds a value for '%s' that no property at the new parent or"
              + " glossary accepts. Remove the value, or declare '%s' there so that it accepts the"
              + " value.")
          .formatted(term, property, property);
      case NameClash -> ("'%s' declares '%s', and the new parent or glossary already declares a"
              + " property with that name. Rename one of them first.")
          .formatted(term, property);
      case RequiredValueMissing -> ("'%s' has no value for '%s', which is required at the new"
              + " parent or glossary. Add the value first.")
          .formatted(term, property);
    };
  }

  private void addConflict(final String term, final String property, final MoveProblemKind kind) {
    conflictTotal++;
    if (conflicts.size() < SAMPLE_LIMIT) {
      conflicts.add(problem(term, property, kind));
    }
  }

  private void addMissing(final String term, final String property) {
    missingTotal++;
    if (missing.size() < SAMPLE_LIMIT) {
      missing.add(problem(term, property, MoveProblemKind.RequiredValueMissing));
    }
  }

  private static GlossaryTermMoveProblem problem(
      final String term, final String property, final MoveProblemKind kind) {
    return new GlossaryTermMoveProblem().withTerm(term).withProperty(property).withKind(kind);
  }
}
