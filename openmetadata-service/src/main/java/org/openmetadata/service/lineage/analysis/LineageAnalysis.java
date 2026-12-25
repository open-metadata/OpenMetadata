package org.openmetadata.service.lineage.analysis;

import static java.util.stream.Collectors.toSet;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Stream;
import org.openmetadata.schema.api.lineage.EsLineageData;
import org.openmetadata.schema.api.lineage.ImpactResult;
import org.openmetadata.schema.api.lineage.ImpactSort;
import org.openmetadata.schema.api.lineage.LineageAnswer;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.schema.api.lineage.LineageMatch;
import org.openmetadata.schema.api.lineage.LineagePath;
import org.openmetadata.schema.api.lineage.LineagePaths;
import org.openmetadata.schema.api.lineage.LineagePathsRequest;
import org.openmetadata.schema.api.lineage.LineageQuery;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.lineage.model.LineageEdge;
import org.openmetadata.service.lineage.model.LineageNode;
import org.openmetadata.service.lineage.read.CallerVisibility;
import org.openmetadata.service.lineage.read.EdgeDetailsReader;
import org.openmetadata.service.lineage.read.LineageReads;
import org.openmetadata.service.lineage.read.MergedEdge;
import org.openmetadata.service.lineage.read.WalkVisibility;
import org.openmetadata.service.lineage.sql.SqlColumnStore;
import org.openmetadata.service.search.lineage.LineageDocuments;

/**
 * Answers questions about lineage for one caller. The screen, its CSV, an agent and a build all come
 * through here, so the same question has the same answer everywhere.
 */
public final class LineageAnalysis {
  private static final int NO_PIPELINE = 0;

  /** Everything a query led to, before a page is cut from it. */
  record Findings(
      LineageQuery query,
      List<EntityReference> roots,
      ImpactQuestion question,
      Impact all,
      Impact matching) {}

  private final LineageReads reads;
  private final LineageDocuments documents;
  private final Function<List<EntityReference>, Set<UUID>> hiddenFrom;
  private final QuestionReader questions;
  private final ImpactAnalyzer analyzer;
  private final ImpactMatcher matcher;
  private final AnswerWriter writer;
  private final ImpactOrder order;

  public LineageAnalysis(
      final LineageReads reads,
      final LineageDocuments documents,
      final Function<List<EntityReference>, Set<UUID>> hiddenFrom) {
    final SqlColumnStore columns = new SqlColumnStore();
    this.reads = reads;
    this.documents = documents;
    this.hiddenFrom = hiddenFrom;
    this.questions = new QuestionReader(reads, columns, documents, hiddenFrom);
    this.analyzer = new ImpactAnalyzer(reads, columns);
    this.matcher = new ImpactMatcher(reads, columns, documents);
    this.writer = new AnswerWriter(columns, documents);
    this.order = new ImpactOrder(documents);
  }

  /** The same analysis of the lineage as it was at an earlier time. */
  LineageAnalysis asOf(final long time) {
    return new LineageAnalysis(reads.asOf(time), documents, hiddenFrom);
  }

  /** Those of the reached assets that {@code match} is about. */
  Impact narrowed(final Findings found, final LineageMatch match) throws IOException {
    return matcher.matching(
        found.matching(), new LineageQuery().withMatch(match), found.question());
  }

  List<EntityReference> firstOf(final Impact impact, final LineageQuery query, final int limit)
      throws IOException {
    return order.all(impact, query).stream()
        .limit(limit)
        .map(impact.nodes()::get)
        .map(LineageNode::reference)
        .toList();
  }

  public LineageAnswer answer(final LineageQuery query) throws IOException {
    final StepTimer timer = new StepTimer();
    final Findings found = find(query, timer);
    final Impact impact = found.matching();
    final List<Integer> page =
        timer.time("sort", impact.reached().size(), () -> order.page(impact, query));
    final LineageAnswer answer =
        AnswerWriter.counts(impact)
            .withRoots(found.roots())
            .withUnmappedEdges(found.question().columns().isEmpty() ? null : impact.unmapped())
            .withGroups(
                timer.time(
                    "group",
                    query.getGroupBy().size(),
                    () -> writer.groups(impact, query.getGroupBy())))
            .withData(
                timer.time(
                    "rows",
                    page.size(),
                    () ->
                        writer.rows(
                            page,
                            impact,
                            query,
                            matcher.endpointsAmong(page, found.all(), found.question()))));
    if (Boolean.TRUE.equals(query.getIncludeEdges())) {
      answer.setEdges(timer.time("edges", page.size(), () -> edgesAmong(page, found)));
    }
    timer.logIfSlow(found.roots());
    return Boolean.TRUE.equals(query.getExplain()) ? answer.withSteps(timer.steps()) : answer;
  }

  /** The whole answer as CSV. The walk is done before this returns, the rows are read as written. */
  public ImpactCsv csv(final LineageQuery query) throws IOException {
    final Findings found = find(query, new StepTimer());
    final Impact impact = found.matching();
    final List<Integer> all = order.all(impact, query);
    return new ImpactCsv(
        position -> {
          final List<Integer> page =
              all.stream().skip(position).limit(ImpactCsv.ROWS_PER_PAGE).toList();
          return page.isEmpty() ? List.of() : writer.rows(page, impact, query, Set.of());
        });
  }

  /** Every matching asset, in the order of the query. */
  public List<LineageNode> matching(final LineageQuery query) throws IOException {
    final Impact impact = find(query, new StepTimer()).matching();
    return order.all(impact, query).stream().map(impact.nodes()::get).toList();
  }

  // The schema cannot give a default to a property that refers to another definition.
  private static void setDefaults(final LineageQuery query) {
    query.setDirection(
        Objects.requireNonNullElse(query.getDirection(), LineageDirection.DOWNSTREAM));
    query.setSort(Objects.requireNonNullElse(query.getSort(), ImpactSort.DEPTH));
  }

  Findings find(final LineageQuery query, final StepTimer timer) throws IOException {
    setDefaults(query);
    final List<EntityReference> roots = questions.rootsOf(query);
    final WalkVisibility visibility = visibility(query.getIncludeDeleted());
    final ImpactQuestion question =
        timer.time("resolve", roots.size(), () -> questions.read(query, roots, visibility));
    final Impact all = timer.time("walk", 0, () -> analyzer.analyze(question));
    final Impact matching =
        timer.time("filter", all.reached().size(), () -> matcher.matching(all, query, question));
    return new Findings(query, roots, question, all, matching);
  }

  WalkVisibility visibility(final Boolean includeDeleted) {
    return new CallerVisibility(reads.nodes(), Boolean.TRUE.equals(includeDeleted), hiddenFrom);
  }

  /** Why an asset is part of an analysis: the ways that lead to it, with what runs each step. */
  public LineagePaths paths(final LineagePathsRequest request) throws IOException {
    final Findings found = find(request.getQuery(), new StepTimer());
    final EntityReference target = QuestionReader.reference(request.getTo(), Include.ALL);
    final int targetKey = reads.nodeOf(target).nodeKey();
    final PathFinder.Paths paths =
        new PathFinder(
                EdgeDetailsReader.merge(travelled(found.all(), found.question())),
                startsOf(found.question()),
                found.question().direction())
            .to(targetKey, request.getLimit());
    final Map<MergedEdge, EsLineageData> views =
        views(paths.found().stream().flatMap(List::stream).distinct().toList(), found);
    return new LineagePaths()
        .withMore(paths.more())
        .withPaths(
            paths.found().stream()
                .map(path -> new LineagePath().withEdges(path.stream().map(views::get).toList()))
                .toList());
  }

  // An edge that leads only to an asset with no recorded use is not a way the change travels.
  private static List<LineageEdge> travelled(final Impact impact, final ImpactQuestion question) {
    return impact.edges().stream()
        .filter(
            edge -> {
              final ReachedAsset far = impact.reached().get(edge.far(question.direction()));
              return far != null && far.result() != ImpactResult.NO_RECORDED_USE;
            })
        .toList();
  }

  private static Set<Integer> startsOf(final ImpactQuestion question) {
    final Set<Integer> starts = new HashSet<>();
    question.assets().forEach(root -> starts.add(root.nodeKey()));
    question.columns().keySet().forEach(root -> starts.add(root.nodeKey()));
    return starts;
  }

  private List<EsLineageData> edgesAmong(final List<Integer> page, final Findings found) {
    final Set<Integer> shown = startsOf(found.question());
    shown.addAll(page);
    final List<MergedEdge> edges =
        EdgeDetailsReader.merge(
            found.all().edges().stream()
                .filter(edge -> shown.contains(edge.toKey()))
                .filter(edge -> shown.contains(edge.fromKey()) || shown.contains(edge.viaKey()))
                .toList());
    return List.copyOf(views(edges, found).values());
  }

  /**
   * The edges with their details. The column mappings are left out unless columns were followed:
   * those of an edge between two wide tables are a megabyte.
   */
  private Map<MergedEdge, EsLineageData> views(
      final Collection<MergedEdge> edges, final Findings found) {
    final List<MergedEdge> wanted = new ArrayList<>(edges);
    final Map<Integer, LineageNode> named = new HashMap<>(found.all().nodes());
    found.question().assets().forEach(root -> named.put(root.nodeKey(), root));
    final Set<Integer> unnamed =
        wanted.stream()
            .flatMap(edge -> Stream.of(edge.fromKey(), edge.toKey(), edge.primary().viaKey()))
            .filter(key -> key != NO_PIPELINE && !named.containsKey(key))
            .collect(toSet());
    found.question().visibility().visible(unnamed).forEach(node -> named.put(node.nodeKey(), node));
    final List<MergedEdge> visible =
        wanted.stream()
            .filter(edge -> named.containsKey(edge.fromKey()) && named.containsKey(edge.toKey()))
            .toList();
    final boolean followsColumns = !found.question().columns().isEmpty();
    final List<EsLineageData> data = reads.details().view(visible, named, followsColumns);
    final Map<MergedEdge, EsLineageData> views = new HashMap<>();
    for (int i = 0; i < visible.size(); i++) {
      views.put(visible.get(i), data.get(i));
    }
    return views;
  }
}
