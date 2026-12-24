package org.openmetadata.service.lineage.analysis;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.openmetadata.service.Entity;

/** What a schema, database or service stands for when a change starts at it: the assets inside. */
final class AssetContainers {
  private static final Set<String> IN_A_DATABASE = Set.of(Entity.TABLE, Entity.STORED_PROCEDURE);
  private static final Set<String> IN_A_DRIVE =
      Set.of(Entity.DIRECTORY, Entity.FILE, Entity.SPREADSHEET, Entity.WORKSHEET);

  private static final Map<String, Set<String>> ASSETS_INSIDE =
      Map.ofEntries(
          Map.entry(Entity.DATABASE_SERVICE, IN_A_DATABASE),
          Map.entry(Entity.DATABASE, IN_A_DATABASE),
          Map.entry(Entity.DATABASE_SCHEMA, IN_A_DATABASE),
          Map.entry(
              Entity.DASHBOARD_SERVICE,
              Set.of(Entity.DASHBOARD, Entity.DASHBOARD_DATA_MODEL, Entity.CHART)),
          Map.entry(Entity.MESSAGING_SERVICE, Set.of(Entity.TOPIC)),
          Map.entry(Entity.PIPELINE_SERVICE, Set.of(Entity.PIPELINE)),
          Map.entry(Entity.MLMODEL_SERVICE, Set.of(Entity.MLMODEL)),
          Map.entry(Entity.STORAGE_SERVICE, Set.of(Entity.CONTAINER)),
          Map.entry(Entity.SEARCH_SERVICE, Set.of(Entity.SEARCH_INDEX)),
          Map.entry(Entity.API_SERVICE, Set.of(Entity.API_ENDPOINT)),
          Map.entry(Entity.API_COLLECTION, Set.of(Entity.API_ENDPOINT)),
          Map.entry(Entity.DRIVE_SERVICE, IN_A_DRIVE),
          Map.entry(Entity.DIRECTORY, IN_A_DRIVE));

  private AssetContainers() {}

  /** The types of the assets inside, or none when the type is an asset of its own. */
  static Set<String> typesInside(final String entityType) {
    return ASSETS_INSIDE.getOrDefault(entityType, Set.of());
  }

  /** Every type that holds assets. */
  static List<String> types() {
    return List.copyOf(ASSETS_INSIDE.keySet());
  }
}
