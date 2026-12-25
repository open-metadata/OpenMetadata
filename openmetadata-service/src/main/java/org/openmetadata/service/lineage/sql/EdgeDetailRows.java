package org.openmetadata.service.lineage.sql;

import static java.util.function.Function.identity;
import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.toMap;
import static org.openmetadata.service.lineage.sql.SharedRows.chunks;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import org.openmetadata.service.Entity;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.EdgeDAO;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.EdgeMapping;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.EdgePayload;

/** The rows that are shown for an edge and never walked. */
public final class EdgeDetailRows {
  public Map<Long, EdgePayload> payloads(final Collection<Long> edgeKeys) {
    return chunks(edgeKeys).stream()
        .flatMap(chunk -> edges().payloads(chunk).stream())
        .collect(toMap(EdgePayload::edgeKey, identity()));
  }

  public Map<Long, List<EdgeMapping>> mappings(final Collection<Long> edgeKeys) {
    return chunks(edgeKeys).stream()
        .flatMap(chunk -> edges().mappingsOf(chunk).stream())
        .collect(groupingBy(EdgeMapping::edgeKey));
  }

  /** How many column mappings these edges have together. */
  public long countMappings(final Collection<Long> edgeKeys) {
    return chunks(edgeKeys).stream().mapToLong(chunk -> edges().countMappings(chunk)).sum();
  }

  private static EdgeDAO edges() {
    return Entity.getCollectionDAO().lineageEdgeDAO();
  }
}
