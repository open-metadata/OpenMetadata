package org.openmetadata.service.lineage.analysis;

import static java.util.stream.Collectors.toMap;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.openmetadata.schema.api.lineage.LineageOverview;
import org.openmetadata.schema.api.lineage.OverviewBy;
import org.openmetadata.schema.api.lineage.OverviewEdge;
import org.openmetadata.schema.api.lineage.OverviewGroup;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.JoinedPair;

/**
 * The groups of an overview, which are numbered by their place in the list, and what joins them:
 * {@code assetEdges} how many pairs of assets, {@code drawn} the edge that someone drew between the
 * two groups themselves.
 */
record CountedOverview(
    OverviewBy by,
    List<OverviewGroup> groups,
    Map<GroupPair, Integer> assetEdges,
    Map<GroupPair, JoinedPair> drawn,
    long countedAt) {

  /** Every pair of groups that is joined either way, with the number of asset edges behind it. */
  Map<GroupPair, Integer> pairs() {
    return Stream.concat(assetEdges.keySet().stream(), drawn.keySet().stream())
        .distinct()
        .collect(toMap(pair -> pair, pair -> assetEdges.getOrDefault(pair, 0)));
  }

  LineageOverview toAnswer() {
    final Map<GroupPair, Integer> pairs = pairs();
    final Set<Integer> joined =
        pairs.keySet().stream()
            .flatMap(pair -> Stream.of(pair.from(), pair.to()))
            .collect(Collectors.toSet());
    return new LineageOverview()
        .withBy(by)
        .withCountedAt(countedAt)
        .withGroups(
            IntStream.range(0, groups.size())
                .filter(number -> groups.get(number).getAssets() > 0 || joined.contains(number))
                .mapToObj(groups::get)
                .toList())
        .withEdges(pairs.entrySet().stream().map(this::edge).toList());
  }

  private OverviewEdge edge(final Map.Entry<GroupPair, Integer> pair) {
    return new OverviewEdge()
        .withFrom(groups.get(pair.getKey().from()).getKey())
        .withTo(groups.get(pair.getKey().to()).getKey())
        .withAssetEdges(pair.getValue());
  }
}
