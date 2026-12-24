package org.openmetadata.service.search.lineage;

import jakarta.ws.rs.core.Response;
import java.io.IOException;
import java.util.Map;
import java.util.Optional;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/** The data quality lineage of an asset as the lineage tables answer it. */
public final class DataQualityLineage {
  private DataQualityLineage() {}

  /**
   * What is upstream of {@code root} and has a failing test, for {@code caller}. {@code hops} counts
   * the asset itself as the first. Empty while lineage is read from search, and for a type of
   * asset that has no id.
   */
  public static Optional<Response> of(
      final EntityReference root,
      final int hops,
      final String filter,
      final boolean includeDeleted,
      final SubjectContext caller)
      throws IOException {
    return root.getId() == null
        ? Optional.empty()
        : LineageGraphs.ask(
                caller, graphs -> graphs.failingUpstream(root, hops, filter, includeDeleted))
            .map(
                answer ->
                    Response.ok(Map.of("nodes", answer.nodes(), "edges", answer.edges())).build());
  }
}
