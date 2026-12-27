package org.openmetadata.service.search.security;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.jdbi3.KnowledgePageRepository.KNOWLEDGE_PAGE_ENTITY;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.ViewPermissionFilter;

/**
 * An indexed article, file or folder carries the name of the folder or article that holds it. A
 * reader who may open the one but not the other gets it without that name, as when it is read
 * directly. What a request leaves out of the documents cannot be checked, so it counts as hidden.
 */
public final class ContainerSearchNames {
  private static final List<String> CONTAINER_FIELDS = List.of("parent", "folder");
  private static final Set<String> CONTAINER_TYPES = Set.of(KNOWLEDGE_PAGE_ENTITY, Entity.FOLDER);
  private static final Set<String> CONTAINED_TYPES =
      Set.of(KNOWLEDGE_PAGE_ENTITY, Entity.FOLDER, Entity.CONTEXT_FILE);
  private static final Set<String> NAMELESS_FIELDS =
      Set.of("id", "id.keyword", "type", "type.keyword", "deleted");

  /** Which of the references the caller may not view. */
  interface HiddenContainers {
    Set<UUID> among(SecurityContext caller, List<EntityReference> references);
  }

  private final HiddenContainers hidden;

  /** Whether there can be a container the caller may not view; for most callers there is none. */
  private final Predicate<SecurityContext> mayHide;

  public ContainerSearchNames(Authorizer authorizer) {
    this(
        new ViewPermissionFilter(authorizer)::hiddenIds,
        caller -> ViewPermissionFilter.mayHide(caller, CONTAINER_TYPES));
  }

  ContainerSearchNames(HiddenContainers hidden, Predicate<SecurityContext> mayHide) {
    this.hidden = hidden;
    this.mayHide = mayHide;
  }

  /**
   * Takes hidden names out of the found documents.
   *
   * @param sortField what the documents are sorted by, whose values the response repeats
   */
  public Response redact(Response response, SecurityContext caller, String sortField) {
    Response result = response;
    if (response.getStatus() == Response.Status.OK.getStatusCode()
        && response.getEntity() instanceof String json
        && CONTAINER_FIELDS.stream().anyMatch(field -> isNamed(json, sortField, field))
        && mayHide.test(caller)) {
      JsonNode root = JsonUtils.readTree(json);
      if (removeHidden(containersIn(root, sortField), caller)) {
        result = Response.fromResponse(response).entity(root.toString()).build();
      }
    }
    return result;
  }

  /** Refuses to group by the names of containers, because a group cannot be checked. */
  public void requireGroupable(
      String field, Collection<String> entityTypes, SecurityContext caller) {
    boolean isName =
        CONTAINER_FIELDS.stream()
            .anyMatch(
                container ->
                    isWithin(field, container)
                        && !NAMELESS_FIELDS.contains(field.substring(container.length() + 1)));
    // An index that is not known by name can hold anything.
    boolean mayBeContained =
        entityTypes.isEmpty() || entityTypes.stream().anyMatch(CONTAINED_TYPES::contains);
    if (isName && mayBeContained && mayHide.test(caller)) {
      throw new AuthorizationException(
          "You can't group by " + field + ", because some folders or articles are not open to you");
    }
  }

  private static boolean isNamed(String json, String sortField, String field) {
    return json.contains("\"" + field + "\"") || isWithin(sortField, field);
  }

  private static boolean isWithin(String path, String field) {
    return !nullOrEmpty(path) && path.startsWith(field + ".");
  }

  private static List<Container> containersIn(JsonNode root, String sortField) {
    Stream<JsonNode> grouped =
        root.path("aggregations").findValues("hits").stream().map(hits -> hits.path("hits"));
    return Stream.concat(Stream.of(root.at("/hits/hits")), grouped)
        .flatMap(hits -> StreamSupport.stream(hits.spliterator(), false))
        .flatMap(
            hit ->
                CONTAINER_FIELDS.stream()
                    .map(field -> new Container(hit, field, isWithin(sortField, field))))
        .filter(Container::mayBeNamed)
        .toList();
  }

  private boolean removeHidden(List<Container> containers, SecurityContext caller) {
    List<EntityReference> references =
        containers.stream().flatMap(item -> item.reference().stream()).distinct().toList();
    Set<UUID> hiddenIds = references.isEmpty() ? Set.of() : hidden.among(caller, references);
    List<Container> toRemove =
        containers.stream()
            .filter(
                container ->
                    container
                        .reference()
                        .map(reference -> hiddenIds.contains(reference.getId()))
                        .orElse(true))
            .toList();
    toRemove.forEach(Container::remove);
    return !toRemove.isEmpty();
  }

  private record Container(JsonNode hit, String field, boolean isSortedBy) {
    private JsonNode value() {
      return hit.path("_source").path(field);
    }

    private String type() {
      return value().path("type").asText();
    }

    /** The parent of a domain or a directory is named too, and is not a container. */
    boolean mayBeNamed() {
      return (value().isObject() || isSortedBy)
          && (type().isEmpty() || CONTAINER_TYPES.contains(type()));
    }

    /** Empty when the document does not say which container this is. */
    Optional<EntityReference> reference() {
      String id = value().path("id").asText();
      return id.isEmpty() || type().isEmpty()
          ? Optional.empty()
          : Optional.of(new EntityReference().withId(UUID.fromString(id)).withType(type()));
    }

    /** The first sort value is the one of the field the request sorts by; the rest break ties. */
    void remove() {
      if (hit.path("_source") instanceof ObjectNode source) {
        source.remove(field);
      }
      if (isSortedBy && hit.path("sort") instanceof ArrayNode sortValues && !sortValues.isEmpty()) {
        sortValues.setNull(0);
      }
    }
  }
}
