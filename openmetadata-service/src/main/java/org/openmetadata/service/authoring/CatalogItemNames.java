package org.openmetadata.service.authoring;

import jakarta.ws.rs.core.SecurityContext;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jsoup.nodes.Element;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.service.security.ViewPermissionFilter;

/**
 * The full names of the catalog items an article shows, for one reader. An item the reader may not
 * view, or that was deleted, has no name here, so none can reach the reader. Text prepared for
 * nobody in particular names nothing.
 */
record CatalogItemNames(Map<UUID, String> names) {

  static CatalogItemNames visibleTo(
      SecurityContext reader, ViewPermissionFilter filter, Element article) {
    Map<UUID, String> names = new HashMap<>();
    if (reader != null) {
      CatalogItems.idsByType(article)
          .forEach((type, ids) -> names.putAll(visibleNames(reader, filter, type, ids)));
    }
    return new CatalogItemNames(names);
  }

  private static Map<UUID, String> visibleNames(
      SecurityContext reader, ViewPermissionFilter filter, String type, Set<UUID> ids) {
    List<EntityReference> existing = CatalogItems.existing(type, ids);
    Set<UUID> visible = new HashSet<>(filter.viewableIds(reader, existing));
    return existing.stream()
        .filter(item -> visible.contains(item.getId()))
        .collect(Collectors.toMap(EntityReference::getId, EntityReference::getFullyQualifiedName));
  }

  Optional<String> nameOf(Element item) {
    return CatalogItems.idOf(item).map(names::get);
  }
}
