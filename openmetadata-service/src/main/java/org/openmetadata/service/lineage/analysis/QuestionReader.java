package org.openmetadata.service.lineage.analysis;

import static java.util.stream.Collectors.toSet;
import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import jakarta.ws.rs.BadRequestException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import org.openmetadata.schema.api.lineage.LineageBoundary;
import org.openmetadata.schema.api.lineage.LineageEdgeQuery;
import org.openmetadata.schema.api.lineage.LineageQuery;
import org.openmetadata.schema.api.lineage.LineageRoot;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.lineage.model.ColumnName;
import org.openmetadata.service.lineage.model.EdgeFilter;
import org.openmetadata.service.lineage.model.LineageEdge;
import org.openmetadata.service.lineage.model.LineageNode;
import org.openmetadata.service.lineage.model.LineageSource;
import org.openmetadata.service.lineage.read.LineageReads;
import org.openmetadata.service.lineage.read.WalkRequest;
import org.openmetadata.service.lineage.read.WalkVisibility;
import org.openmetadata.service.lineage.sql.SqlColumnStore;
import org.openmetadata.service.search.SearchUtils;
import org.openmetadata.service.search.lineage.LineageDocuments;
import org.openmetadata.service.security.AuthorizationException;

/** Looks up everything a query names, and checks that the caller may start where it starts. */
final class QuestionReader {
  /** A column has the domains and data products of its table, and a document of its own. */
  private static final String NOT_A_COLUMN =
      "{\"query\":{\"bool\":{\"must_not\":[{\"term\":{\"entityType\":\"%s\"}}]}}}"
          .formatted(Entity.TABLE_COLUMN);

  /** The assets a root stands for. {@code cut} says that there are more. */
  private record Starts(Collection<LineageNode> assets, boolean cut) {}

  private static final Starts NOTHING_INSIDE = new Starts(List.of(), false);

  private final LineageReads reads;
  private final SqlColumnStore columns;
  private final LineageDocuments documents;
  private final Function<List<EntityReference>, Set<UUID>> hiddenFrom;

  QuestionReader(
      final LineageReads reads,
      final SqlColumnStore columns,
      final LineageDocuments documents,
      final Function<List<EntityReference>, Set<UUID>> hiddenFrom) {
    this.reads = reads;
    this.columns = columns;
    this.documents = documents;
    this.hiddenFrom = hiddenFrom;
  }

  /** The assets the query names, as the caller is shown them. */
  List<EntityReference> rootsOf(final LineageQuery query) {
    final Include include =
        Boolean.TRUE.equals(query.getIncludeDeleted()) ? Include.ALL : Include.NON_DELETED;
    final List<EntityReference> roots =
        query.getRoots().stream().map(root -> reference(root, include)).toList();
    final Set<UUID> hidden = hiddenFrom.apply(roots);
    if (!hidden.isEmpty()) {
      throw new AuthorizationException("You may not view every asset this analysis starts at");
    }
    return roots;
  }

  static EntityReference reference(final LineageRoot root, final Include include) {
    if (root.getId() == null && nullOrEmpty(root.getFullyQualifiedName())) {
      throw new BadRequestException("A lineage root needs an id or a fullyQualifiedName");
    }
    return root.getId() == null
        ? Entity.getEntityReferenceByName(root.getType(), root.getFullyQualifiedName(), include)
        : Entity.getEntityReferenceById(root.getType(), root.getId(), include);
  }

  ImpactQuestion read(
      final LineageQuery query, final List<EntityReference> roots, final WalkVisibility visibility)
      throws IOException {
    final Set<LineageNode> assets = new LinkedHashSet<>();
    final Map<LineageNode, List<Integer>> changedColumns = new HashMap<>();
    boolean cut = false;
    for (int i = 0; i < roots.size(); i++) {
      final List<String> names = listOrEmpty(query.getRoots().get(i).getColumns());
      if (names.isEmpty()) {
        final Starts starts = standingFor(roots.get(i), visibility);
        assets.addAll(starts.assets());
        cut |= starts.cut();
      } else {
        final LineageNode asset = reads.nodeOf(roots.get(i));
        changedColumns.put(asset, columnKeys(asset, names));
      }
    }
    return ImpactQuestion.builder()
        .assets(List.copyOf(assets))
        .columns(changedColumns)
        .carried(carriedBy(assets))
        .startsCut(cut)
        .direction(query.getDirection())
        .maxDepth(Optional.ofNullable(query.getToDepth()).orElse(WalkRequest.ANY_DEPTH))
        .edges(edgeFilter(query.getEdges()))
        .unmapped(query.getEdges() == null ? null : query.getEdges().getWithoutColumns())
        .boundary(boundary(query.getStopAt()))
        .visibility(visibility)
        .budget(reads.budget())
        .build();
  }

  private List<Integer> columnKeys(final LineageNode asset, final List<String> names) {
    return columns.find(
        asset.nodeKey(), names.stream().map(name -> ColumnName.of(name, asset.fqn())).toList());
  }

  /** The asset itself, and those inside it if it is a container. */
  private Starts standingFor(final EntityReference root, final WalkVisibility visibility)
      throws IOException {
    final LineageNode node = reads.nodeOf(root);
    final Set<String> types = AssetContainers.typesInside(root.getType());
    final Starts inside =
        switch (root.getType()) {
          case Entity.DOMAIN -> grouped("domains.id", root, visibility);
          case Entity.DATA_PRODUCT -> grouped("dataProducts.id", root, visibility);
          default -> types.isEmpty() ? NOTHING_INSIDE : inside(node, types, visibility);
        };
    final Set<LineageNode> assets = new LinkedHashSet<>(List.of(node));
    assets.addAll(inside.assets());
    return new Starts(assets, inside.cut());
  }

  private Starts inside(
      final LineageNode container, final Set<String> types, final WalkVisibility visibility) {
    final int most = reads.budget().maxNodes();
    final List<Integer> found = reads.inside(container, most);
    return new Starts(
        visibility.visible(found).stream()
            .filter(asset -> types.contains(asset.entityType()))
            .toList(),
        found.size() == most);
  }

  private Starts grouped(
      final String field, final EntityReference group, final WalkVisibility visibility)
      throws IOException {
    final Set<UUID> found =
        documents.withValue(field, group.getId().toString(), NOT_A_COLUMN).keySet();
    return new Starts(
        visibility.visible(reads.keysOf(found)), found.size() == LineageDocuments.MOST_FOUND);
  }

  private List<LineageEdge> carriedBy(final Collection<LineageNode> assets) {
    final List<LineageEdge> carried = new ArrayList<>();
    assets.stream()
        .filter(asset -> SearchUtils.isConnectedVia(asset.entityType()))
        .forEach(pipeline -> carried.addAll(reads.runBy(pipeline)));
    return carried;
  }

  private EdgeFilter edgeFilter(final LineageEdgeQuery edges) {
    return edges == null
        ? EdgeFilter.ALL
        : new EdgeFilter(
            listOrEmpty(edges.getSources()).stream()
                .flatMap(source -> codesOf(source).stream())
                .collect(toSet()),
            listOrEmpty(edges.getPipelines()).isEmpty()
                ? Set.of()
                : withNoneAsNothing(reads.keysOf(edges.getPipelines())),
            edges.getSeenFrom(),
            edges.getSeenTo());
  }

  // An empty set would follow every edge, not none.
  private static Set<Integer> withNoneAsNothing(final Collection<Integer> keys) {
    return keys.isEmpty() ? Set.of(-1) : Set.copyOf(keys);
  }

  private static List<Integer> codesOf(final String source) {
    final List<Integer> codes =
        Arrays.stream(LineageSource.values())
            .filter(known -> known.shownAs().value().equals(source))
            .map(LineageSource::code)
            .toList();
    if (codes.isEmpty()) {
      throw new BadRequestException("Unknown lineage source: " + source);
    }
    return codes;
  }

  private static Predicate<LineageNode> boundary(final LineageBoundary stopAt) {
    final Set<String> types =
        stopAt == null ? Set.of() : Set.copyOf(listOrEmpty(stopAt.getEntityTypes()));
    final List<String> services = stopAt == null ? List.of() : listOrEmpty(stopAt.getServices());
    return node ->
        types.contains(node.entityType())
            || services.stream().anyMatch(service -> node.fqn().startsWith(service + "."));
  }
}
