/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package org.openmetadata.service.search.lineage;

import static org.openmetadata.service.Entity.FIELD_ENTITY_TYPE;
import static org.openmetadata.service.Entity.FIELD_FULLY_QUALIFIED_NAME_HASH_KEYWORD;
import static org.openmetadata.service.search.SearchClient.FQN_FIELD;
import static org.openmetadata.service.search.SearchUtils.getLineageDirection;
import static org.openmetadata.service.search.SearchUtils.getUpstreamLineageListIfExist;

import com.github.benmanes.caffeine.cache.AsyncCache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.api.lineage.EsLineageData;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.service.search.SearchConstants;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * The walk behind Impact Analysis: from a root, depth by depth, the nodes its lineage reaches, each
 * at the shallowest depth it is reached
 * (ADR:2026-12-22-impact-analysis-counts-each-asset-once-from-one-cached-walk). Pages, node filters
 * and counts of one lineage read one cached walk. The index searches it runs and the database check
 * for references the index does not have are passed in, so it walks any index the same way.
 */
@Slf4j
public final class LineageDepthWalk {

  /** One hop of a walk: the documents these traversal terms match, with {@code fields}. */
  @FunctionalInterface
  public interface HopSearch {
    List<Map<String, Object>> search(
        LineageDirection direction,
        Map<String, Set<String>> terms,
        String queryFilter,
        boolean includeDeleted,
        List<String> fields)
        throws IOException;
  }

  /** Whole documents for at most one search window of keys: by id keyed by id, else by FQN. */
  @FunctionalInterface
  public interface DocumentSearch {
    Map<String, Map<String, Object>> search(
        Set<String> keys, List<String> fields, Boolean includeDeleted) throws IOException;
  }

  /** The first of these references whose entity exists in the database, deleted or not. */
  @FunctionalInterface
  public interface ExistingEntities {
    Optional<EntityReference> first(List<EntityReference> references);
  }

  /** The search document's id, which is the id of the entity it holds. */
  static final String DOCUMENT_ID = "_id";

  /**
   * Nodes held across every cached walk. A walk of a ~7,000-node impact analysis is ~3 MB (each
   * node's FQN, depth, entity id and type), so this holds the recently read lineages of a busy server
   * in ~130 MB.
   */
  private static final long CACHE_MAX_NODES = 300_000;

  /** Long enough to page and filter one impact analysis without walking it again. */
  private static final Duration CACHE_TTL = Duration.ofMinutes(2);

  private final HopSearch hops;
  private final DocumentSearch byId;
  private final DocumentSearch byHash;
  private final ExistingEntities database;

  /**
   * Each walk is shared as a future, so concurrent reads of one uncached walk wait for one walk,
   * which runs on the first reader's thread outside the cache's lock
   * (ADR:2026-10-14-cache-misses-that-do-io-load-outside-the-cache-lock).
   */
  private final AsyncCache<CachedWalkKey, LineageDepths> walks =
      Caffeine.newBuilder()
          .maximumWeight(CACHE_MAX_NODES)
          .weigher((CachedWalkKey key, LineageDepths depths) -> Math.max(1, depths.size()))
          .expireAfterWrite(CACHE_TTL)
          .buildAsync();

  /**
   * Advanced whenever lineage or a lineage asset changes on this server, once its search update has
   * been refreshed, so a walk that starts after the advance reads the change.
   */
  private final AtomicLong generation = new AtomicLong();

  LineageDepthWalk(
      HopSearch hops, DocumentSearch byId, DocumentSearch byHash, ExistingEntities database) {
    this.hops = hops;
    this.byId = byId;
    this.byHash = byHash;
    this.database = database;
  }

  /** A walk as cached: keyed by the generation it was walked in. */
  private record CachedWalkKey(long generation, LineageWalkKey walk) {}

  /** A node one hop reached: its FQN, and the id and type of the entity reached under it. */
  private record Hop(String fqn, String id, String type) {}

  /** Drops every cached walk; a walk running now is not served to reads that start later. */
  public void forget() {
    generation.incrementAndGet();
    walks.synchronous().invalidateAll();
  }

  /**
   * The nodes a walk from the root reaches within {@code key.depth()} hops, each at the shallowest
   * depth it is reached. A walk goes on only through nodes {@code counted} holds (every node when
   * it is null); only a walk over every node is cached, since {@code counted} differs per caller.
   */
  public LineageDepths depths(LineageWalkKey key, Set<String> counted) throws IOException {
    return counted == null ? shared(key) : walk(key, counted);
  }

  private LineageDepths shared(LineageWalkKey key) throws IOException {
    CompletableFuture<LineageDepths> mine = new CompletableFuture<>();
    CompletableFuture<LineageDepths> running =
        walks.asMap().putIfAbsent(new CachedWalkKey(generation.get(), key), mine);
    if (running == null) {
      complete(mine, key);
    }
    return joined(running == null ? mine : running);
  }

  private void complete(CompletableFuture<LineageDepths> walk, LineageWalkKey key) {
    try {
      walk.complete(walk(key, null));
    } catch (IOException | RuntimeException e) {
      walk.completeExceptionally(e);
    } finally {
      // An error escaping the walk leaves no result; readers sharing it must not wait for ever.
      walk.completeExceptionally(new IOException("Lineage walk ended without a result"));
    }
  }

  private static LineageDepths joined(CompletableFuture<LineageDepths> walk) throws IOException {
    LineageDepths depths;
    try {
      depths = walk.join();
    } catch (CompletionException e) {
      throw rethrown(e.getCause());
    }
    return depths;
  }

  private static IOException rethrown(Throwable cause) {
    if (cause instanceof RuntimeException runtime) {
      throw runtime;
    }
    return cause instanceof IOException io ? io : new IOException(cause);
  }

  private LineageDepths walk(LineageWalkKey key, Set<String> counted) throws IOException {
    WalkState state = new WalkState(key.fqn());
    Map<String, String> frontier = Map.of(FullyQualifiedName.buildHash(key.fqn()), key.fqn());
    UUID hopRootId = key.rootId();
    for (int depth = 1; depth <= key.depth() && !frontier.isEmpty(); depth++) {
      List<Hop> reached = hopFrom(frontier, hopRootId, depth, key, state);
      frontier = state.record(reached, depth, counted);
      hopRootId = null;
    }
    return new LineageDepths(state.reachedByFqn, state.outOfStep);
  }

  /** What one walk has reached so far. */
  private static final class WalkState {
    private final Map<String, LineageDepths.Reached> reachedByFqn = new LinkedHashMap<>();
    private final Set<String> reached = new HashSet<>();
    private String outOfStep;

    private WalkState(String rootFqn) {
      reached.add(rootFqn);
    }

    /** Records the nodes first reached at {@code depth}; returns those the walk goes on from. */
    private Map<String, String> record(List<Hop> hops, int depth, Set<String> counted) {
      Map<String, String> next = new HashMap<>();
      for (Hop hop : hops) {
        if (reached.add(hop.fqn())) {
          reachedByFqn.put(
              hop.fqn(),
              new LineageDepths.Reached(
                  depth, hop.id(), hop.type() == null ? null : hop.type().intern()));
          if (LineageVisibility.counts(counted, hop.fqn())) {
            next.put(FullyQualifiedName.buildHash(hop.fqn()), hop.fqn());
          }
        }
      }
      return next;
    }
  }

  /** The nodes one hop from {@code frontier} reaches that the walk has not reached yet. */
  private List<Hop> hopFrom(
      Map<String, String> frontier, UUID hopRootId, int depth, LineageWalkKey key, WalkState state)
      throws IOException {
    // An upstream hop reads its frontier's own documents, and the root's is never filtered out.
    String hopFilter =
        key.direction() == LineageDirection.UPSTREAM && depth == 1 ? null : key.structuralFilter();
    List<Hop> candidates = new ArrayList<>();
    for (Map<String, Object> document :
        hops.search(
            key.direction(),
            AbstractLineageGraphBuilder.hopTerms(
                getLineageDirection(key.direction(), key.connectedVia()),
                frontier.keySet(),
                hopRootId),
            hopFilter,
            key.includeDeleted(),
            hopFields(key))) {
      reachedFrom(document, key, frontier.keySet(), hopRootId).stream()
          .filter(hop -> !state.reached.contains(hop.fqn()))
          .forEach(candidates::add);
    }
    return key.direction() == LineageDirection.UPSTREAM
        ? readableParents(candidates, key, state)
        : candidates;
  }

  /**
   * The parents an upstream hop names that the walk can read: their own documents exist, match the
   * request's deleted flag and pass its structural filter. A downstream hop reaches only documents
   * its search returned; an upstream hop reads parents off its frontier's edges, so it reads them
   * once more. A parent left out by the deleted flag or the filter is not counted or listed. An edge
   * whose parent id is no longer indexed (the parent was recreated) reads the parent by its name. A
   * parent the index has under neither is left out: when its entity is gone too, the edge is left
   * over from a hard delete; when its entity still exists, the index is out of step with it, which
   * the walk records so a page cut from it fails while its counts still answer.
   */
  private List<Hop> readableParents(List<Hop> candidates, LineageWalkKey key, WalkState state)
      throws IOException {
    Map<String, Hop> unreadById = new LinkedHashMap<>();
    Map<String, Hop> unreadByHash = new LinkedHashMap<>();
    for (Hop candidate : candidates) {
      if (candidate.id() == null) {
        unreadByHash.putIfAbsent(FullyQualifiedName.buildHash(candidate.fqn()), candidate);
      } else {
        unreadById.putIfAbsent(candidate.id(), candidate);
      }
    }
    List<Hop> readable = new ArrayList<>(readParents(DOCUMENT_ID, unreadById.keySet(), key));
    readable.forEach(parent -> unreadById.remove(parent.id()));
    notIndexedById(unreadById)
        .forEach(hop -> unreadByHash.putIfAbsent(FullyQualifiedName.buildHash(hop.fqn()), hop));
    List<Hop> readByName =
        readParents(FIELD_FULLY_QUALIFIED_NAME_HASH_KEYWORD, unreadByHash.keySet(), key);
    readable.addAll(readByName);
    Set<String> readFqns = readByName.stream().map(Hop::fqn).collect(Collectors.toSet());
    unreadByHash.values().removeIf(hop -> readFqns.contains(hop.fqn()));
    recordOutOfStep(notIndexedByName(unreadByHash.values()), state);
    return readable;
  }

  /** The documents {@code field} matches that the walk can read, as the hops they would record. */
  private List<Hop> readParents(String field, Set<String> values, LineageWalkKey key)
      throws IOException {
    List<Hop> parents = new ArrayList<>();
    for (Set<String> batch : AbstractLineageGraphBuilder.batches(new ArrayList<>(values))) {
      for (Map<String, Object> document :
          hops.search(
              LineageDirection.UPSTREAM,
              Map.of(field, batch),
              key.structuralFilter(),
              key.includeDeleted(),
              List.of(FQN_FIELD, SearchConstants.ID, FIELD_ENTITY_TYPE))) {
        parents.add(hopTo(document));
      }
    }
    return parents;
  }

  /** Of these hops, keyed by id, those the index has no document for under that id at all. */
  private List<Hop> notIndexedById(Map<String, Hop> hopsById) throws IOException {
    Set<String> indexed =
        hopsById.isEmpty()
            ? Set.of()
            : documentsById(hopsById.keySet(), List.of(FQN_FIELD), null).keySet();
    return hopsById.entrySet().stream()
        .filter(hop -> !indexed.contains(hop.getKey()))
        .map(Map.Entry::getValue)
        .toList();
  }

  /** Of these hops, those the index has no document for under their name at all. */
  private List<Hop> notIndexedByName(Collection<Hop> unread) throws IOException {
    Set<String> indexed =
        unread.isEmpty()
            ? Set.of()
            : documentsByHash(
                    unread.stream()
                        .map(hop -> FullyQualifiedName.buildHash(hop.fqn()))
                        .collect(Collectors.toSet()),
                    List.of(FQN_FIELD),
                    null)
                .keySet();
    return unread.stream().filter(hop -> !indexed.contains(hop.fqn())).toList();
  }

  private void recordOutOfStep(List<Hop> missing, WalkState state) {
    if (state.outOfStep == null && !missing.isEmpty()) {
      database
          .first(missing.stream().map(hop -> reference(hop.fqn(), hop.id(), hop.type())).toList())
          .ifPresent(
              existing -> {
                state.outOfStep = existing.getFullyQualifiedName();
                LOG.warn(
                    "Lineage parent {} exists but the search index has no document for it; the"
                        + " counts leave it out and pages fail until it is reindexed",
                    state.outOfStep);
              });
    }
  }

  /**
   * The page's whole documents, with {@code fields}, beside the {@code known} ones (the root, as it
   * was loaded). Each other node is the entity the walk reached under its FQN, read by its id, since
   * another entity may share the FQN; the walk already decided which nodes the page holds, so it
   * reads them whether deleted or not. A node no longer found by its id (recreated since the walk) is
   * read by its FQN. One found by neither is left off when its entity is gone too (hard-deleted
   * since the walk). The page fails when its entity still exists, or when the walk met a parent the
   * index is out of step with, rather than leave the page silently short
   * (ADR:2026-10-27-a-missing-search-lineage-root-returns-404).
   */
  public Map<String, Map<String, Object>> pageDocuments(
      List<String> pageFqns,
      List<String> fields,
      Map<String, Map<String, Object>> known,
      LineageDepths depths)
      throws IOException {
    depths
        .outOfStep()
        .ifPresent(
            fqn -> {
              throw new MissingLineageEntityException(fqn);
            });
    Map<String, Map<String, Object>> documents = new HashMap<>(known);
    Map<String, String> fqnById = new HashMap<>();
    for (String fqn : pageFqns) {
      String id = depths.idOf(fqn);
      if (!documents.containsKey(fqn) && id != null) {
        fqnById.put(id, fqn);
      }
    }
    documentsById(fqnById.keySet(), fields, null)
        .forEach((id, document) -> documents.put(fqnById.get(id), document));
    Set<String> unread = new LinkedHashSet<>(pageFqns);
    unread.removeAll(documents.keySet());
    documents.putAll(readByName(unread, fields));
    failIfAnyExists(
        unread.stream()
            .filter(fqn -> !documents.containsKey(fqn))
            .map(fqn -> reference(fqn, depths.idOf(fqn), depths.typeOf(fqn)))
            .toList());
    return documents;
  }

  private Map<String, Map<String, Object>> readByName(Set<String> fqns, List<String> fields)
      throws IOException {
    return documentsByHash(
        fqns.stream().map(FullyQualifiedName::buildHash).collect(Collectors.toSet()), fields, null);
  }

  /** Fails when one of these references, missing from the index, still names an entity. */
  private void failIfAnyExists(List<EntityReference> missing) {
    if (!missing.isEmpty()) {
      database
          .first(missing)
          .ifPresent(
              existing -> {
                throw new MissingLineageEntityException(existing.getFullyQualifiedName());
              });
    }
  }

  /** Documents by id in batches the search result window takes, keyed by id. */
  private Map<String, Map<String, Object>> documentsById(
      Set<String> ids, List<String> fields, Boolean includeDeleted) throws IOException {
    Map<String, Map<String, Object>> documents = new HashMap<>();
    for (Set<String> batch : AbstractLineageGraphBuilder.batches(new ArrayList<>(ids))) {
      documents.putAll(byId.search(batch, fields, includeDeleted));
    }
    return documents;
  }

  /** Documents by FQN hash in batches the search result window takes, keyed by FQN. */
  private Map<String, Map<String, Object>> documentsByHash(
      Set<String> hashes, List<String> fields, Boolean includeDeleted) throws IOException {
    Map<String, Map<String, Object>> documents = new HashMap<>();
    for (Set<String> batch : AbstractLineageGraphBuilder.batches(new ArrayList<>(hashes))) {
      documents.putAll(byHash.search(batch, fields, includeDeleted));
    }
    return documents;
  }

  /**
   * A downstream hop's search already matched an edge from the frontier, so its documents are read
   * with their name only, unless a time window or a pipeline-connected root needs each edge.
   */
  private static boolean checksEdges(LineageWalkKey key) {
    return key.startTime() != null || key.endTime() != null || key.connectedVia();
  }

  private static List<String> hopFields(LineageWalkKey key) {
    List<String> fields = new ArrayList<>();
    if (key.direction() == LineageDirection.DOWNSTREAM) {
      fields.addAll(
          checksEdges(key) ? AbstractLineageGraphBuilder.LINEAGE_WALK_FIELDS : List.of(FQN_FIELD));
      fields.addAll(List.of(SearchConstants.ID, FIELD_ENTITY_TYPE));
    } else {
      fields.addAll(
          List.of(
              FQN_FIELD,
              "upstreamLineage.fromEntity.fullyQualifiedName",
              "upstreamLineage.fromEntity.id",
              "upstreamLineage.fromEntity.type"));
      if (checksEdges(key)) {
        fields.addAll(List.of("upstreamLineage.createdAt", "upstreamLineage.updatedAt"));
      }
      if (key.connectedVia()) {
        fields.addAll(
            List.of(
                SearchConstants.ID,
                "upstreamLineage.pipeline.id",
                "upstreamLineage.pipeline.fqnHash"));
      }
    }
    return fields;
  }

  /** The nodes one hop's document leads to: itself downstream, its parents upstream. */
  private static List<Hop> reachedFrom(
      Map<String, Object> document,
      LineageWalkKey key,
      Set<String> frontierHashes,
      UUID hopRootId) {
    List<Hop> reached;
    if (key.direction() == LineageDirection.DOWNSTREAM) {
      reached =
          !checksEdges(key) || hasEdgeFromFrontier(document, key, frontierHashes, hopRootId)
              ? List.of(hopTo(document))
              : List.of();
    } else {
      reached = parentsReachedThrough(document, key, frontierHashes, hopRootId);
    }
    return reached;
  }

  private static boolean hasEdgeFromFrontier(
      Map<String, Object> document,
      LineageWalkKey key,
      Set<String> frontierHashes,
      UUID hopRootId) {
    return getUpstreamLineageListIfExist(document, key.startTime(), key.endTime()).stream()
        .anyMatch(
            edge ->
                edge.getFromEntity() != null
                    && AbstractLineageGraphBuilder.startsInFrontier(
                        edge.getFromEntity(), frontierHashes, hopRootId));
  }

  /**
   * The parents an upstream hop reaches through {@code document}: every parent when the document is
   * in the frontier. A pipeline-connected hop also matches documents through the edges a frontier
   * pipeline runs; of those, it reaches only the parents of the edges that pipeline runs.
   */
  private static List<Hop> parentsReachedThrough(
      Map<String, Object> document,
      LineageWalkKey key,
      Set<String> frontierHashes,
      UUID hopRootId) {
    boolean inFrontier = !key.connectedVia() || isInFrontier(document, frontierHashes, hopRootId);
    return getUpstreamLineageListIfExist(document, key.startTime(), key.endTime()).stream()
        .filter(edge -> edge.getFromEntity() != null)
        .filter(edge -> inFrontier || runsThroughFrontier(edge, frontierHashes, hopRootId))
        .map(
            edge ->
                new Hop(
                    edge.getFromEntity().getFullyQualifiedName(),
                    Objects.toString(edge.getFromEntity().getId(), null),
                    edge.getFromEntity().getType()))
        .toList();
  }

  private static boolean isInFrontier(
      Map<String, Object> document, Set<String> frontierHashes, UUID hopRootId) {
    return hopRootId == null
        ? frontierHashes.contains(FullyQualifiedName.buildHash(document.get(FQN_FIELD).toString()))
        : hopRootId.toString().equals(Objects.toString(document.get(SearchConstants.ID), null));
  }

  private static boolean runsThroughFrontier(
      EsLineageData edge, Set<String> frontierHashes, UUID hopRootId) {
    Map<?, ?> pipeline = edge.getPipeline() instanceof Map<?, ?> map ? map : Map.of();
    String pipelineHash = Objects.toString(pipeline.get("fqnHash"), null);
    return hopRootId == null
        ? pipelineHash != null && frontierHashes.contains(pipelineHash)
        : hopRootId.toString().equals(Objects.toString(pipeline.get("id"), null));
  }

  /** The hop to the entity {@code document} holds. */
  private static Hop hopTo(Map<String, Object> document) {
    return new Hop(
        document.get(FQN_FIELD).toString(),
        Objects.toString(document.get(SearchConstants.ID), null),
        Objects.toString(document.get(FIELD_ENTITY_TYPE), null));
  }

  private static EntityReference reference(String fqn, String id, String type) {
    UUID uuid = null;
    if (id != null) {
      try {
        uuid = UUID.fromString(id);
      } catch (IllegalArgumentException e) {
        LOG.debug("Lineage reference {} has a non-UUID id {}", fqn, id);
      }
    }
    return new EntityReference().withId(uuid).withType(type).withFullyQualifiedName(fqn);
  }
}
