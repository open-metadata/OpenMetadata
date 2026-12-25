package org.openmetadata.service.authoring;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jsoup.nodes.Element;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;

/** The tables, metrics and glossary terms an article shows in its live blocks. */
public final class CatalogItems {
  private static final String KIND = "data-kind";
  private static final String ID = "data-id";
  private static final Map<String, String> ENTITY_TYPES =
      Map.of("metric", Entity.METRIC, "term", Entity.GLOSSARY_TERM);

  private CatalogItems() {}

  /** The items {@code html} shows that still exist. */
  public static List<EntityReference> shownIn(String html) {
    Map<String, Set<UUID>> idsByType =
        nullOrEmpty(html) ? Map.of() : idsByType(ArticleMarkdown.parse(html));
    return idsByType.entrySet().stream()
        .flatMap(items -> existing(items.getKey(), items.getValue()).stream())
        .toList();
  }

  static List<EntityReference> existing(String entityType, Set<UUID> ids) {
    return Entity.getEntityReferencesByIds(entityType, List.copyOf(ids), Include.NON_DELETED);
  }

  static Map<String, Set<UUID>> idsByType(Element article) {
    return article.select("div[data-type=catalog-item]").stream()
        .filter(item -> idOf(item).isPresent())
        .collect(
            Collectors.groupingBy(
                item -> ENTITY_TYPES.getOrDefault(item.attr(KIND), Entity.TABLE),
                Collectors.mapping(item -> idOf(item).orElseThrow(), Collectors.toSet())));
  }

  static Optional<UUID> idOf(Element item) {
    Optional<UUID> id = Optional.empty();
    try {
      id = Optional.of(UUID.fromString(item.attr(ID)));
    } catch (IllegalArgumentException notChosenYet) {
      // A block whose item nobody picked has no id.
    }
    return id;
  }
}
