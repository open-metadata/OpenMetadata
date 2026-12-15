package org.openmetadata.service.search;

import static org.openmetadata.service.Entity.FIELD_DOMAINS;
import static org.openmetadata.service.Entity.FIELD_OWNERS;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.EntityDAO;
import org.openmetadata.service.jdbi3.EntityRepository;

/** Restricts transitive database hierarchy updates to entries that inherit through the changed entity. */
final class InheritedReferenceListGuard {
  // The immediate and transitive parent references actually carried by these search entries.
  // A test case uses its table here even when it also belongs to a separately owned test suite.
  private static final Map<String, List<String>> INTERMEDIATE_TYPES =
      Map.of(
          Entity.DATABASE_SERVICE, List.of(Entity.DATABASE, Entity.DATABASE_SCHEMA, Entity.TABLE),
          Entity.DATABASE, List.of(Entity.DATABASE_SCHEMA, Entity.TABLE),
          Entity.DATABASE_SCHEMA, List.of(Entity.TABLE));

  private static final String CHECK_PARENT =
      """
      boolean inheritsThroughParent(def child, def nearerSources) {
        boolean inherits = true;
        for (def source : nearerSources.entrySet()) {
          def ancestor = child[source.getKey()];
          if (ancestor != null && source.getValue().containsKey(ancestor.id)) {
            inherits = false;
            break;
          }
        }
        return inherits;
      }
      """;

  private static final Selection OWNERS =
      new Selection("nearerOwners", Relationship.OWNS, List.of(Entity.USER, Entity.TEAM));
  private static final Selection DOMAINS =
      new Selection("nearerDomains", Relationship.HAS, List.of(Entity.DOMAIN));

  private record Selection(String parameter, Relationship relation, List<String> fromTypes) {}

  private InheritedReferenceListGuard() {}

  static boolean hasIntermediateTypes(String entityType) {
    return INTERMEDIATE_TYPES.containsKey(entityType);
  }

  static String condition(String field) {
    return switch (field) {
      case FIELD_OWNERS -> condition(OWNERS);
      case FIELD_DOMAINS -> condition(DOMAINS);
      default -> "";
    };
  }

  private static String condition(Selection selection) {
    return "inheritsThroughParent(ctx._source, params.%s) && ".formatted(selection.parameter());
  }

  static String bind(
      String script, Map<String, Object> params, String entityType, Collection<String> parentFqns) {
    if (params.containsKey("updatedOwners") || params.containsKey("removedOwners")) {
      params.put(OWNERS.parameter(), nearerSources(entityType, parentFqns, OWNERS));
    }
    if (params.containsKey("updatedDomains") || params.containsKey("removedDomains")) {
      params.put(DOMAINS.parameter(), nearerSources(entityType, parentFqns, DOMAINS));
    }
    boolean guarded =
        params.containsKey(OWNERS.parameter()) || params.containsKey(DOMAINS.parameter());
    return guarded ? CHECK_PARENT + script : script;
  }

  private static Map<String, Map<String, Boolean>> nearerSources(
      String entityType, Collection<String> parentFqns, Selection selection) {
    Map<String, Map<String, Boolean>> result = new HashMap<>();
    for (String intermediateType : INTERMEDIATE_TYPES.getOrDefault(entityType, List.of())) {
      Map<String, Boolean> ids = ownValueIds(intermediateType, parentFqns, selection);
      if (!ids.isEmpty()) {
        result.put(intermediateType, ids);
      }
    }
    return result;
  }

  private static Map<String, Boolean> ownValueIds(
      String entityType, Collection<String> parentFqns, Selection selection) {
    EntityRepository<?> repository = Entity.getEntityRepository(entityType);
    EntityDAO<?> dao = repository.getDao();
    Map<String, Boolean> ids = new HashMap<>();
    for (String fqn : parentFqns) {
      dao.listDescendantIdsRelatedFrom(fqn, entityType, selection.relation(), selection.fromTypes())
          .forEach(id -> ids.put(id, true));
    }
    return ids;
  }
}
