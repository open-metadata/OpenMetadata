package org.openmetadata.service.search.lineage;

import java.io.IOException;
import java.util.Arrays;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.openmetadata.schema.api.lineage.EsLineageData;
import org.openmetadata.schema.api.lineage.OverviewBy;
import org.openmetadata.schema.api.lineage.SearchLineageResult;

/**
 * How all services, domains or data products depend on each other, counted from the edges between
 * their assets. Search still says which of them match a filter.
 */
public final class CountedPlatformLineage {
  private CountedPlatformLineage() {}

  /**
   * The edges into the services, domains or data products of {@code platform}, which are named by
   * {@code view}. Empty for any other view, and while lineage is read from search.
   */
  public static Optional<Map<String, EsLineageData>> edgesInto(
      final String view, final SearchLineageResult platform) throws IOException {
    final Optional<OverviewBy> by =
        Arrays.stream(OverviewBy.values())
            .filter(groups -> groups.value().equalsIgnoreCase(view))
            .findFirst();
    return by.isEmpty()
        ? Optional.empty()
        : LineageGraphs.ask(null, graphs -> graphs.edgesInto(by.get(), idsOf(platform)));
  }

  private static Set<UUID> idsOf(final SearchLineageResult platform) {
    return platform.getNodes().values().stream()
        .map(node -> UUID.fromString(node.getEntity().get("id").toString()))
        .collect(Collectors.toSet());
  }
}
