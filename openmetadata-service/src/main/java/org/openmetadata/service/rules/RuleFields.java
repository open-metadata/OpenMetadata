package org.openmetadata.service.rules;

import com.fasterxml.jackson.core.JsonProcessingException;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The root entity fields a JSON Logic rule reads, so an entity loaded with only those fields gives
 * the rule every value it would see with all fields loaded. A rule whose reads cannot be named
 * before it runs — a computed or whole-data {@code var}, {@code missing}, an operation not listed
 * here — may read any field.
 *
 * <p>Inside {@code some}, {@code all}, {@code none}, {@code filter}, {@code map} and the reducer of
 * {@code reduce}, a {@code var} reads the current element, not the entity, so it names no entity
 * field. {@code isOwner}, {@code isReviewer} and {@code isUpdated*} read {@code owners}, {@code
 * reviewers} and {@code updatedAt} without a {@code var} (see {@link JsonLogicUtils}).
 */
public final class RuleFields {
  private static final String VAR = "var";
  private static final String REDUCE = "reduce";
  private static final Set<String> ELEMENT_SCOPED = Set.of("map", "filter", "all", "none", "some");
  private static final Set<String> READS_WHOLE_DATA = Set.of("missing", "missing_some");
  private static final Map<String, String> READS_WITHOUT_VAR =
      Map.of(
          LogicOps.CustomLogicOps.IS_OWNER.key, "owners",
          LogicOps.CustomLogicOps.IS_REVIEWER.key, "reviewers",
          LogicOps.CustomLogicOps.IS_UPDATED_BEFORE.key, "updatedAt",
          LogicOps.CustomLogicOps.IS_UPDATED_AFTER.key, "updatedAt");
  private static final Set<String> ARGUMENT_ONLY_OPERATIONS =
      Set.of(
          "if",
          "?:",
          "==",
          "===",
          "!=",
          "!==",
          "!",
          "!!",
          "and",
          "or",
          ">",
          ">=",
          "<",
          "<=",
          "max",
          "min",
          "+",
          "-",
          "*",
          "/",
          "%",
          "merge",
          "in",
          "cat",
          "substr",
          "log",
          LogicOps.CustomLogicOps.LENGTH.key,
          LogicOps.CustomLogicOps.CONTAINS.key,
          LogicOps.CustomLogicOps.IS_PROPERTY_SET.key,
          "multipleUsersOrSingleTeamOwnership",
          "validateDataProductDomainMatch",
          "filterReferenceByType",
          "filterTagsBySource");

  private RuleFields() {}

  /** The root entity fields {@code rule} reads, or empty when it may read any field. */
  public static Optional<Set<String>> readBy(String rule) {
    Set<String> fields = new HashSet<>();
    boolean named;
    try {
      named = collect(RuleEngine.parseRule(rule), true, fields);
    } catch (JsonProcessingException e) {
      // RuleEngine evaluates a rule it cannot parse to false, whatever the entity holds.
      named = true;
    }
    return named ? Optional.of(Set.copyOf(fields)) : Optional.empty();
  }

  private static boolean collect(Object node, boolean entityScope, Set<String> fields) {
    boolean named = true;
    if (node instanceof List<?> list) {
      named = collectAll(list, entityScope, fields);
    } else if (node instanceof Map<?, ?> map) {
      named = map.size() == 1 && collectOperation(map, entityScope, fields);
    }
    return named;
  }

  private static boolean collectAll(List<?> nodes, boolean entityScope, Set<String> fields) {
    boolean named = true;
    for (Object node : nodes) {
      named &= collect(node, entityScope, fields);
    }
    return named;
  }

  private static boolean collectOperation(Map<?, ?> map, boolean entityScope, Set<String> fields) {
    Map.Entry<?, ?> operation = map.entrySet().iterator().next();
    String name = String.valueOf(operation.getKey());
    List<?> arguments =
        operation.getValue() instanceof List<?> list
            ? list
            : Collections.singletonList(operation.getValue());
    return switch (name) {
      case VAR -> collectVar(arguments, entityScope, fields);
      case REDUCE -> collectReduce(arguments, entityScope, fields);
      default -> collectNamedOperation(name, arguments, entityScope, fields);
    };
  }

  private static boolean collectNamedOperation(
      String name, List<?> arguments, boolean entityScope, Set<String> fields) {
    boolean named;
    if (ELEMENT_SCOPED.contains(name)) {
      named = collectElementScoped(arguments, entityScope, fields);
    } else if (READS_WHOLE_DATA.contains(name)) {
      named = !entityScope;
    } else if (READS_WITHOUT_VAR.containsKey(name)) {
      if (entityScope) {
        fields.add(READS_WITHOUT_VAR.get(name));
      }
      named = collectAll(arguments, entityScope, fields);
    } else {
      named = ARGUMENT_ONLY_OPERATIONS.contains(name) && collectAll(arguments, entityScope, fields);
    }
    return named;
  }

  // Only the first argument is a path; the rest is a default evaluated against no data.
  private static boolean collectVar(List<?> arguments, boolean entityScope, Set<String> fields) {
    Object path = arguments.isEmpty() ? null : arguments.getFirst();
    boolean literalPath = path instanceof String text && !text.isEmpty();
    if (literalPath && entityScope) {
      fields.add(((String) path).split("\\.", 2)[0]);
    }
    return literalPath || !entityScope;
  }

  private static boolean collectElementScoped(
      List<?> arguments, boolean entityScope, Set<String> fields) {
    boolean named = arguments.isEmpty() || collect(arguments.getFirst(), entityScope, fields);
    return named
        && collectAll(
            arguments.subList(Math.min(1, arguments.size()), arguments.size()), false, fields);
  }

  private static boolean collectReduce(List<?> arguments, boolean entityScope, Set<String> fields) {
    boolean named = true;
    for (int i = 0; i < arguments.size(); i++) {
      named &= collect(arguments.get(i), entityScope && i != 1, fields);
    }
    return named;
  }
}
