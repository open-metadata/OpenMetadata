package org.openmetadata.service.search.lineage;

import static java.util.stream.Collectors.groupingBy;

import java.io.IOException;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.openmetadata.schema.api.lineage.EntityCountLineageRequest;
import org.openmetadata.schema.api.lineage.EsLineageData;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.schema.api.lineage.LineagePaginationInfo;
import org.openmetadata.schema.api.lineage.OverviewBy;
import org.openmetadata.schema.api.lineage.SearchLineageRequest;
import org.openmetadata.schema.api.lineage.SearchLineageResult;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.lineage.LineageStores;
import org.openmetadata.service.lineage.analysis.GroupLineage;
import org.openmetadata.service.lineage.analysis.LineageOverviews;
import org.openmetadata.service.lineage.model.EdgeFilter;
import org.openmetadata.service.lineage.model.LineageEdge;
import org.openmetadata.service.lineage.model.LineageNode;
import org.openmetadata.service.lineage.read.CallerVisibility;
import org.openmetadata.service.lineage.read.EdgeDetailsReader;
import org.openmetadata.service.lineage.read.LineageReads;
import org.openmetadata.service.lineage.read.WalkVisibility;
import org.openmetadata.service.security.ViewPermissionFilter;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/** The lineage endpoints as the lineage tables answer them, for one caller. */
public final class LineageGraphs {
  private final LineageReads reads;
  private final LineageDocuments documents;
  private final SubjectContext caller;

  private LineageGraphs(final LineageReads reads, final SubjectContext caller) {
    this.reads = reads;
    this.documents = Entity.getSearchRepository().getSearchClient().lineageDocuments();
    this.caller = caller;
  }

  /** A lineage graph, its counts or a page of it. */
  @FunctionalInterface
  public interface Question<T> {
    T ask(LineageGraphs graphs) throws IOException;
  }

  /** The answer for {@code caller}. Empty while lineage is read from search. */
  public static <T> Optional<T> ask(final SubjectContext caller, final Question<T> question)
      throws IOException {
    return LineageStores.ask(
        caller != null && caller.isBot(), reads -> question.ask(new LineageGraphs(reads, caller)));
  }

  public SearchLineageResult graph(final SearchLineageRequest request) throws IOException {
    final LineageReads lineage =
        lineageAround(request.getEntityType(), request.getStartTime(), request.getEndTime());
    return new TableLineageGraph(lineage, documents)
        .graph(request, visibility(lineage, request.getIncludeDeleted()));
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
    final LineageReads lineage =
        lineageAround(request.getEntityType(), request.getStartTime(), request.getEndTime());
    return new TableLineageGraph(lineage, documents)
        .counts(request, visibility(lineage, request.getIncludeDeleted()));
  }

  public SearchLineageResult page(final EntityCountLineageRequest request) throws IOException {
    final LineageReads lineage =
        lineageAround(request.getEntityType(), request.getStartTime(), request.getEndTime());
    return new TableLineageGraph(lineage, documents)
        .page(request, visibility(lineage, request.getIncludeDeleted()));
  }

  private LineageReads lineageAround(final String type, final Long seenFrom, final Long seenTo) {
    return LineageOverviews.lineageAround(type, EdgeFilter.seenBetween(seenFrom, seenTo), reads);
  }

  /** The edges into each of these assets, without their columns, by the id of the edge. */
  public Map<String, EsLineageData> edgesIntoAssets(final Collection<UUID> assets) {
    final List<LineageEdge> edges =
        reads
            .edges()
            .expand(reads.keysOf(assets), LineageDirection.UPSTREAM, reads.budget().maxEdges());
    final Set<Integer> named =
        edges.stream()
            .flatMap(edge -> Stream.of(edge.fromKey(), edge.toKey(), edge.viaKey()))
            .collect(Collectors.toSet());
    return byId(
        reads.details().view(EdgeDetailsReader.merge(edges), reads.nodes().read(named), false));
  }

  /** The edges into each of these services, domains or data products, by the id of the edge. */
  public Map<String, EsLineageData> edgesInto(final OverviewBy by, final Set<UUID> groups) {
    final GroupLineage lineage = LineageOverviews.asLineage(by, EdgeFilter.ALL, reads.details());
    return byId(lineage.view(lineage.into(groups), lineage.groups(), false));
  }

  private static Map<String, EsLineageData> byId(final List<EsLineageData> edges) {
    return edges.stream().collect(Collectors.toMap(EsLineageData::getDocId, Function.identity()));
  }

  /**
   * The edges that join two of {@code shown}, which hold assets, services, domains and data
   * products: assets are joined to assets, and groups to groups of their own kind.
   */
  public List<EsLineageData> edgesAmong(
      final Collection<EntityReference> shown, final boolean withColumns) {
    final Map<Optional<OverviewBy>, List<EntityReference>> byKind =
        shown.stream().collect(groupingBy(node -> LineageOverviews.groupsOf(node.getType())));
    return byKind.entrySet().stream()
        .filter(kind -> kind.getValue().size() > 1)
        .flatMap(
            kind ->
                edgesAmong(
                    lineageAround(kind.getValue().getFirst().getType(), null, null),
                    kind.getValue(),
                    withColumns)
                    .stream())
        .toList();
  }

  private List<EsLineageData> edgesAmong(
      final LineageReads lineage, final List<EntityReference> shown, final boolean withColumns) {
    final WalkVisibility visibility = visibility(lineage, true);
    final Map<Integer, LineageNode> named =
        new HashMap<>(
            visibility
                .visible(
                    lineage.nodes().keysOf(shown.stream().map(EntityReference::getId).toList()))
                .stream()
                .collect(Collectors.toMap(LineageNode::nodeKey, Function.identity())));
    final List<LineageEdge> among =
        lineage
            .edges()
            .expand(named.keySet(), LineageDirection.UPSTREAM, lineage.budget().maxEdges())
            .stream()
            .filter(edge -> named.containsKey(edge.fromKey()))
            .toList();
    if (withColumns) {
      lineage.requireRoomFor(among.stream().map(LineageEdge::edgeKey).toList());
    }
    visibility
        .visible(among.stream().map(LineageEdge::viaKey).filter(via -> via > 0).distinct().toList())
        .forEach(pipeline -> named.put(pipeline.nodeKey(), pipeline));
    return lineage.details().view(EdgeDetailsReader.merge(among), named, withColumns);
  }

  /** The assets upstream of {@code root} with a failing test, and their edges down to it. */
  FailingUpstream.Answer failingUpstream(
      final EntityReference root, final int hops, final String filter, final boolean includeDeleted)
      throws IOException {
    return new FailingUpstream(reads, documents, visibility(reads, includeDeleted))
        .of(reads.nodeOf(root), hops, filter, includeDeleted ? Include.ALL : Include.NON_DELETED);
  }

  private WalkVisibility visibility(final LineageReads lineage, final Boolean includeDeleted) {
    return new CallerVisibility(
        lineage.nodes(), Boolean.TRUE.equals(includeDeleted), hiddenFrom(caller));
  }

  /** Names the assets {@code caller} may not view. No caller stands for the server itself. */
  public static Function<List<EntityReference>, Set<UUID>> hiddenFrom(final SubjectContext caller) {
    final boolean seesAll = caller == null || caller.isAdmin();
    final ViewPermissionFilter filter = new ViewPermissionFilter(Entity.getAuthorizer());
    return seesAll
        ? assets -> Set.of()
        : new HiddenAssets(
            assets ->
                filter.hiddenIds(SearchLineagePermissionFilter.securityContextOf(caller), assets));
  }
}
