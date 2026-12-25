package org.openmetadata.service.search.security;

import static org.openmetadata.service.jdbi3.KnowledgePageRepository.KNOWLEDGE_PAGE_ENTITY;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.stream.IntStream;
import java.util.stream.StreamSupport;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.ViewPermissionFilter;

/**
 * An indexed article, file or folder carries the name of the folder or article that holds it. A
 * reader who may open the one but not the other gets it without that name, as when it is read
 * directly.
 */
public final class ContainerSearchNames {
  private static final List<String> CONTAINER_FIELDS = List.of("parent", "folder");
  private static final Set<String> CONTAINER_TYPES = Set.of(KNOWLEDGE_PAGE_ENTITY, Entity.FOLDER);

  /** Which of the references the caller may not view. */
  private final BiFunction<SecurityContext, List<EntityReference>, Set<UUID>> hiddenIds;

  public ContainerSearchNames(Authorizer authorizer) {
    this(new ViewPermissionFilter(authorizer)::hiddenIds);
  }

  ContainerSearchNames(BiFunction<SecurityContext, List<EntityReference>, Set<UUID>> hiddenIds) {
    this.hiddenIds = hiddenIds;
  }

  public Response redact(Response response, SecurityContext securityContext) {
    Response result = response;
    if (response.getStatus() == Response.Status.OK.getStatusCode()
        && response.getEntity() instanceof String json
        && CONTAINER_FIELDS.stream().anyMatch(field -> json.contains("\"" + field + "\""))) {
      JsonNode root = JsonUtils.readTree(json);
      if (removeHidden(containersIn(root), securityContext)) {
        result = Response.fromResponse(response).entity(root.toString()).build();
      }
    }
    return result;
  }

  private static List<Container> containersIn(JsonNode root) {
    return StreamSupport.stream(root.at("/hits/hits").spliterator(), false)
        .flatMap(hit -> CONTAINER_FIELDS.stream().map(field -> new Container(hit, field)))
        .filter(container -> CONTAINER_TYPES.contains(container.type()))
        .toList();
  }

  private boolean removeHidden(List<Container> containers, SecurityContext securityContext) {
    List<EntityReference> references =
        containers.stream().map(Container::reference).distinct().toList();
    Set<UUID> hidden =
        references.isEmpty() ? Set.of() : hiddenIds.apply(securityContext, references);
    List<Container> toRemove =
        containers.stream()
            .filter(container -> hidden.contains(container.reference().getId()))
            .toList();
    toRemove.forEach(Container::remove);
    return !toRemove.isEmpty();
  }

  private record Container(JsonNode hit, String field) {
    JsonNode value() {
      return hit.path("_source").path(field);
    }

    String type() {
      return value().path("type").asText();
    }

    EntityReference reference() {
      return new EntityReference()
          .withId(UUID.fromString(value().path("id").asText()))
          .withType(type());
    }

    /** A list sorted by the name of the container repeats that name beside the document. */
    void remove() {
      String name = value().path("displayName").asText();
      ((ObjectNode) hit.path("_source")).remove(field);
      if (hit.path("sort") instanceof ArrayNode sortValues) {
        IntStream.range(0, sortValues.size())
            .filter(index -> name.equals(sortValues.get(index).asText()))
            .forEach(sortValues::setNull);
      }
    }
  }
}
