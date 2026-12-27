package org.openmetadata.service.resources;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import jakarta.ws.rs.core.SecurityContext;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.resources.EntityResource.ReferenceListField;
import org.openmetadata.service.resources.EntityResource.ShownReferenceLists;
import org.openmetadata.service.security.ViewPermissionFilter;

/**
 * Shows an entity that sits in a container without what its reader may not view: the container and
 * the entities a list names. For answers that don't pass through a read of the entity's resource.
 */
public record ContainedEntityView<T extends EntityInterface<?>>(
    Class<T> type, SingleReferenceField<T> container, ReferenceListField<T> list) {

  /** A copy when something is hidden, because the entity itself may be shared. */
  public T visibleTo(SecurityContext reader, ViewPermissionFilter filter, T entity) {
    Set<UUID> hidden = filter.hiddenIds(reader, namedBy(entity));
    T shown = entity;
    if (!hidden.isEmpty()) {
      shown = JsonUtils.deepCopy(entity, type);
      container.clear(shown, hidden);
      ShownReferenceLists.removeHidden(shown, List.of(list), hidden);
    }
    return shown;
  }

  private List<EntityReference> namedBy(T entity) {
    return Stream.concat(
            container.namedBy(entity).stream(), listOrEmpty(list.getter().apply(entity)).stream())
        .toList();
  }
}
