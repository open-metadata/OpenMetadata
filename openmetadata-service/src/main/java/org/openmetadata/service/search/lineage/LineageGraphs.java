package org.openmetadata.service.search.lineage;

import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import org.openmetadata.schema.api.lineage.EntityCountLineageRequest;
import org.openmetadata.schema.api.lineage.LineagePaginationInfo;
import org.openmetadata.schema.api.lineage.SearchLineageRequest;
import org.openmetadata.schema.api.lineage.SearchLineageResult;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.service.Entity;
import org.openmetadata.service.lineage.LineageStores;
import org.openmetadata.service.lineage.read.CallerVisibility;
import org.openmetadata.service.lineage.read.LineageReads;
import org.openmetadata.service.lineage.read.WalkVisibility;
import org.openmetadata.service.security.ViewPermissionFilter;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/** The lineage endpoints as the lineage tables answer them, for one caller. */
public final class LineageGraphs {
  private final LineageReads reads;
  private final TableLineageGraph graph;
  private final SubjectContext caller;

  private LineageGraphs(final LineageReads reads, final SubjectContext caller) {
    this.reads = reads;
    this.graph =
        new TableLineageGraph(
            reads, Entity.getSearchRepository().getSearchClient().lineageDocuments());
    this.caller = caller;
  }

  /** A lineage graph, its counts or a page of it. */
  @FunctionalInterface
  public interface Question<T> {
    T ask(LineageGraphs graphs) throws IOException;
  }

  /**
   * The answer for {@code caller} about an asset of {@code rootType}. Empty while lineage is read
   * from search, and always for a service, domain or data product: what is shown between those is
   * counted from the lineage of their assets, and only search has it.
   */
  public static <T> Optional<T> ask(
      final SubjectContext caller, final String rootType, final Question<T> question)
      throws IOException {
    return isCountedFromAssets(rootType)
        ? Optional.empty()
        : LineageStores.ask(
            caller != null && caller.isBot(),
            reads -> question.ask(new LineageGraphs(reads, caller)));
  }

  /** Whether the lineage of assets of this type is counted from that of the assets in them. */
  public static boolean isCountedFromAssets(final String type) {
    return Entity.DOMAIN.equals(type)
        || Entity.DATA_PRODUCT.equals(type)
        || Entity.getServiceEntityTypes().contains(type);
  }

  public SearchLineageResult graph(final SearchLineageRequest request) throws IOException {
    return graph.graph(request, visibility(request.getIncludeDeleted()));
  }

  /** The graph without pages, with nothing but {@code fields} of each asset. */
  public SearchLineageResult whole(final SearchLineageRequest request, final Set<String> fields)
      throws IOException {
    return graph(
        request
            .withLayerFrom(0)
            .withLayerSize(reads.budget().maxNodes())
            .withIncludeSourceFields(fields));
  }

  public LineagePaginationInfo counts(final SearchLineageRequest request) throws IOException {
    return graph.counts(request, visibility(request.getIncludeDeleted()));
  }

  public SearchLineageResult page(final EntityCountLineageRequest request) throws IOException {
    return graph.page(request, visibility(request.getIncludeDeleted()));
  }

  private WalkVisibility visibility(final Boolean includeDeleted) {
    return new CallerVisibility(
        reads.nodes(), Boolean.TRUE.equals(includeDeleted), hiddenFrom(caller));
  }

  /** Names the assets {@code caller} may not view. No caller stands for the server itself. */
  public static Function<List<EntityReference>, Set<UUID>> hiddenFrom(final SubjectContext caller) {
    final boolean seesAll = caller == null || caller.isAdmin();
    final ViewPermissionFilter filter = new ViewPermissionFilter(Entity.getAuthorizer());
    return seesAll
        ? assets -> Set.of()
        : assets ->
            filter.hiddenIds(SearchLineagePermissionFilter.securityContextOf(caller), assets);
  }
}
