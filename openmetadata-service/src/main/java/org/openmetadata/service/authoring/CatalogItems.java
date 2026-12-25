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

/** The data assets, metrics and glossary terms an article shows in its live blocks. */
public final class CatalogItems {
  private static final String KIND = "data-kind";
  private static final String ID = "data-id";
  private static final String ASSET_TYPE = "data-asset-type";
  private static final Set<String> KINDS_WITH_ASSET_TYPE = Set.of("table", "lineage");

  /** What a block for a data asset, or for its lineage, can show. Unset in the block for a table. */
  public static final Set<String> ASSET_TYPES =
      Set.of(
          Entity.TABLE,
          Entity.DASHBOARD,
          Entity.PIPELINE,
          Entity.MLMODEL,
          Entity.TOPIC,
          Entity.CONTAINER,
          Entity.AI_APPLICATION,
          Entity.LLM_MODEL,
          Entity.MCP_SERVER,
          Entity.PROMPT_TEMPLATE,
          Entity.AI_SKILL,
          Entity.DATA_PRODUCT,
          Entity.CHART,
          Entity.DASHBOARD_DATA_MODEL,
          Entity.STORED_PROCEDURE,
          Entity.DATABASE_SCHEMA,
          Entity.DATABASE,
          Entity.SEARCH_INDEX,
          Entity.API_COLLECTION,
          Entity.API_ENDPOINT,
          Entity.DIRECTORY,
          Entity.FILE,
          Entity.SPREADSHEET,
          Entity.WORKSHEET);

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
                CatalogItems::typeOf,
                Collectors.mapping(item -> idOf(item).orElseThrow(), Collectors.toSet())));
  }

  static String typeOf(Element item) {
    String kind = item.attr(KIND);
    String assetType = item.attr(ASSET_TYPE);
    boolean hasAssetType = KINDS_WITH_ASSET_TYPE.contains(kind) && ASSET_TYPES.contains(assetType);
    return hasAssetType ? assetType : ENTITY_TYPES.getOrDefault(kind, Entity.TABLE);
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
