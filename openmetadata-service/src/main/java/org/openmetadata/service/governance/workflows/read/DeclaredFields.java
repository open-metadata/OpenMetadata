package org.openmetadata.service.governance.workflows.read;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Collection;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.rules.LogicOps.CustomLogicOps;
import org.openmetadata.service.util.EntityUtil.Fields;

/**
 * The fields a workflow step reads, by their top-level names. A step that keeps or writes back the
 * whole entity declares every field; any other declares what its configuration names, and the read
 * asks the repository for those of them it stores apart from the entity's own JSON.
 */
public record DeclaredFields(Set<String> names, boolean all) {
  private static final String EVERY_FIELD = "*";
  private static final Set<String> FIELD_LIST_OPS = Set.of("missing", "missing_some");
  // Their later arguments run on each element, so a var there names an element's field.
  private static final Set<String> ITERATING_OPS =
      Set.of("map", "filter", "reduce", "all", "some", "none");
  private static final String UPDATED_AT = "updatedAt";
  // The custom operations that read a field of the entity itself, not only their arguments.
  private static final Map<String, String> IMPLICIT_FIELDS =
      Map.of(
          CustomLogicOps.IS_REVIEWER.key,
          Entity.FIELD_REVIEWERS,
          CustomLogicOps.IS_OWNER.key,
          Entity.FIELD_OWNERS,
          CustomLogicOps.IS_UPDATED_BEFORE.key,
          UPDATED_AT,
          CustomLogicOps.IS_UPDATED_AFTER.key,
          UPDATED_AT);

  public DeclaredFields {
    names = Set.copyOf(names);
  }

  public static DeclaredFields none() {
    return new DeclaredFields(Set.of(), false);
  }

  /** For a read whose whole entity is kept, copied out or written back. */
  public static DeclaredFields every() {
    return new DeclaredFields(Set.of(), true);
  }

  /** Field paths such as {@code owners} or {@code tags.tagFQN}, declared by their roots. */
  public static DeclaredFields of(Collection<String> paths) {
    Set<String> roots = new HashSet<>();
    paths.stream()
        .filter(path -> path != null && !path.isBlank())
        .map(DeclaredFields::root)
        .forEach(roots::add);
    return new DeclaredFields(roots, false);
  }

  /**
   * The fields JSON logic rules can reach: the roots of their {@code var} references, the names
   * {@code missing} lists, and the fields a custom operation reads from the entity itself. A
   * reference to the whole entity, or one built at run time, needs every field.
   */
  public static DeclaredFields fromRules(String... rules) {
    Set<String> roots = new HashSet<>();
    boolean every = false;
    for (String rule : rules) {
      if (rule != null && !rule.isBlank()) {
        every |= collect(JsonUtils.readTree(rule), roots);
      }
    }
    return new DeclaredFields(every ? Set.of() : roots, every);
  }

  public DeclaredFields and(DeclaredFields other) {
    Set<String> union = new HashSet<>(names);
    union.addAll(other.names);
    boolean both = all || other.all;
    return new DeclaredFields(both ? Set.of() : union, both);
  }

  public boolean covers(DeclaredFields wanted) {
    return all || (!wanted.all && names.containsAll(wanted.names));
  }

  /**
   * The {@code fields} parameter of a read from a repository that stores {@code allowedFields}
   * apart from the entity's own JSON; a declared name it does not store is in the JSON already.
   */
  public String forRead(Set<String> allowedFields) {
    return all
        ? EVERY_FIELD
        : String.join(",", names.stream().filter(allowedFields::contains).sorted().toList());
  }

  /** The fields of a read of {@code repository}'s entity type. */
  public Fields fieldsOf(EntityRepository<?> repository) {
    return repository.getFields(forRead(repository.getAllowedFields()));
  }

  private static String root(String path) {
    int dot = path.indexOf('.');
    return dot < 0 ? path : path.substring(0, dot);
  }

  // True when a reference needs the whole entity.
  private static boolean collect(JsonNode node, Set<String> roots) {
    boolean every = false;
    if (node.isObject()) {
      for (Map.Entry<String, JsonNode> entry : node.properties()) {
        every |= collectOperation(entry.getKey(), entry.getValue(), roots);
      }
    } else if (node.isArray()) {
      for (JsonNode element : node) {
        every |= collect(element, roots);
      }
    }
    return every;
  }

  private static boolean collectOperation(String operation, JsonNode arguments, Set<String> roots) {
    Optional.ofNullable(IMPLICIT_FIELDS.get(operation)).ifPresent(roots::add);
    boolean every;
    if ("var".equals(operation)) {
      every = varRoot(arguments, roots);
    } else if (ITERATING_OPS.contains(operation) && arguments.isArray() && !arguments.isEmpty()) {
      every = collect(arguments.get(0), roots);
    } else {
      if (FIELD_LIST_OPS.contains(operation)) {
        namesIn(arguments, roots);
      }
      every = collect(arguments, roots);
    }
    return every;
  }

  // {"var": "a.b"} or {"var": ["a.b", default]}; a name that is not a literal needs everything.
  private static boolean varRoot(JsonNode reference, Set<String> roots) {
    JsonNode name = reference.isArray() && !reference.isEmpty() ? reference.get(0) : reference;
    boolean every = !name.isTextual() || name.asText().isEmpty();
    if (!every) {
      roots.add(root(name.asText()));
    }
    return every;
  }

  // The field names missing and missing_some list, at any depth of their arguments.
  private static void namesIn(JsonNode arguments, Set<String> roots) {
    if (arguments.isTextual()) {
      roots.add(root(arguments.asText()));
    } else if (arguments.isArray()) {
      arguments.forEach(argument -> namesIn(argument, roots));
    }
  }
}
