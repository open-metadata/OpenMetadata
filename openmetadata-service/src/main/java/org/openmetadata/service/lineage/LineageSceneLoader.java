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

package org.openmetadata.service.lineage;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.lineage.LineageSceneCounts.syntheticCountEntity;
import static org.openmetadata.service.lineage.LineageSceneCounts.syntheticCountFqn;
import static org.openmetadata.service.lineage.LineageSceneEdges.allEdges;
import static org.openmetadata.service.lineage.LineageSceneEdges.hasRelationshipIdentity;
import static org.openmetadata.service.lineage.LineageSceneEdges.lineageEdgeKey;
import static org.openmetadata.service.lineage.LineageSceneHierarchy.lensRef;
import static org.openmetadata.service.lineage.LineageSceneMapper.SERVICE_ENTITY_TYPES;
import static org.openmetadata.service.lineage.LineageSceneMapper.listValue;
import static org.openmetadata.service.lineage.LineageSceneMapper.mapValue;
import static org.openmetadata.service.lineage.LineageSceneMapper.sourceFieldsForBand;
import static org.openmetadata.service.lineage.LineageSceneMapper.stringValue;
import static org.openmetadata.service.lineage.LineageSceneMapper.toAsset;
import static org.openmetadata.service.lineage.LineageSceneSearch.DATABASE_FQN_KEYWORD_FIELD;
import static org.openmetadata.service.lineage.LineageSceneSearch.ENTITY_FQN_FIELD;
import static org.openmetadata.service.lineage.LineageSceneSearch.MAX_ROOT_PARTICIPANTS;
import static org.openmetadata.service.lineage.LineageSceneSearch.MAX_ROOT_RESPONSE_BYTES;
import static org.openmetadata.service.lineage.LineageSceneSearch.ROOT_ASSET_ENTITY_TYPES;
import static org.openmetadata.service.lineage.LineageSceneSearch.ROOT_HYDRATION_MIN_BUDGET_BYTES;
import static org.openmetadata.service.lineage.LineageSceneSearch.ROOT_PARTICIPANT_RESPONSE_BUDGET_BYTES;
import static org.openmetadata.service.lineage.LineageSceneSearch.UPSTREAM_LINEAGE_DOC_ID_FIELD;
import static org.openmetadata.service.lineage.LineageSceneSearch.focusedAssetFieldName;
import static org.openmetadata.service.lineage.LineageSceneSearch.logDatabaseReindexRequired;
import static org.openmetadata.service.lineage.LineageSceneSearch.normalizedKey;
import static org.openmetadata.service.lineage.LineageSceneSearch.rootAssetFieldName;
import static org.openmetadata.service.lineage.LineageSceneTasks.bestEffortTask;
import static org.openmetadata.service.lineage.LineageSceneTasks.runBounded;
import static org.openmetadata.service.search.SearchClient.DATA_ASSET_SEARCH_ALIAS;
import static org.openmetadata.service.search.SearchClient.UPSTREAM_LINEAGE_FIELD;
import static org.openmetadata.service.search.SearchUtils.getRelationshipRef;
import static org.openmetadata.service.search.SearchUtils.getRequiredLineageFields;
import static org.openmetadata.service.search.SearchUtils.getUpstreamLineageListIfExist;
import static org.openmetadata.service.search.SearchUtils.isConnectedVia;
import static org.openmetadata.service.util.LineageUtil.getNodeInformation;

import com.google.common.annotations.VisibleForTesting;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.api.lineage.EsLineageData;
import org.openmetadata.schema.api.lineage.LineageBand;
import org.openmetadata.schema.api.lineage.LineageLens;
import org.openmetadata.schema.api.lineage.RelationshipRef;
import org.openmetadata.schema.api.lineage.SearchLineageRequest;
import org.openmetadata.schema.api.lineage.SearchLineageResult;
import org.openmetadata.schema.type.lineage.NodeInformation;
import org.openmetadata.service.lineage.LineageSceneCounts.RootAssetCounts;
import org.openmetadata.service.lineage.LineageSceneMapper.Ref;
import org.openmetadata.service.lineage.LineageSceneMapper.SceneAsset;
import org.openmetadata.service.lineage.LineageSceneSearch.BoundedAssetsResult;
import org.openmetadata.service.lineage.LineageSceneSearch.RootParticipantsResult;
import org.openmetadata.service.lineage.LineageSceneSearch.SearchRootAssetsResult;
import org.openmetadata.service.lineage.LineageSceneTasks.IOTask;
import org.openmetadata.service.search.SearchRepository;

@Slf4j
final class LineageSceneLoader {
  private final SearchRepository repository;
  private final LineageSceneRequest request;
  private final LineageSceneSearch search;
  private final LineageSceneCounts counts;

  LineageSceneLoader(SearchRepository repository, LineageSceneRequest request) {
    this.repository = repository;
    this.request = request;
    this.search = new LineageSceneSearch(repository, request);
    this.counts = new LineageSceneCounts(repository, request, search);
  }

  private static final int ROOT_ASSET_PAGE_SIZE = 25;

  private static final int FOCUSED_CHILD_LINEAGE_LOOKUP_LIMIT = 50;

  private static final int FOCUSED_CHILD_LINEAGE_PARALLELISM = 6;

  private static final int FOCUSED_CHILD_LINEAGE_SIZE = 25;

  private static final int ROOT_LINEAGE_HYDRATION_BATCH_SIZE = 250;

  private static final int FIELD_ROOT_LINEAGE_HYDRATION_BATCH_SIZE = 50;

  static SearchLineageResult emptyLineage() {
    return new SearchLineageResult()
        .withNodes(new LinkedHashMap<>())
        .withUpstreamEdges(new LinkedHashMap<>())
        .withDownstreamEdges(new LinkedHashMap<>());
  }

  LoadedScene load() throws IOException {
    FetchedLineage fetched =
        shouldLoadFocusedChildrenOnly()
            ? new FetchedLineage(emptyLineage(), false)
            : fetchLineage();
    SearchLineageResult lineage = fetched.lineage();
    boolean sampled = fetched.sampled();
    if (!request.hasFocus()) {
      sampled |= enrichRootSceneAssets(lineage);
    } else if (request.band() != LineageBand.LAYER) {
      FocusedAssetsResult focused = enrichFocusedSceneAssets(lineage);
      sampled |= focused.sampled();
      counts.enrichFocusedContainerTotals(lineage);
      sampled |= enrichFocusedChildLineage(lineage, focused.seeds());
    }
    return new LoadedScene(lineage, sampled);
  }

  private boolean shouldLoadFocusedChildrenOnly() {
    return request.hasFocus()
        && request.band() == LineageBand.ASSET
        && !nullOrEmpty(focusedAssetFieldName(request.entityType()));
  }

  FetchedLineage fetchLineage() throws IOException {
    FetchedLineage fetched;
    if (!request.hasFocus()) {
      fetched =
          request.requiresEntityAuthorization()
              ? fetchAuthorizedRootLineage()
              : new FetchedLineage(
                  repository.searchPlatformLineage(
                      request.lens().value(),
                      request.queryFilterJson(),
                      request.includeDeleted(),
                      request.subjectContext()),
                  false);
    } else {
      fetched =
          new FetchedLineage(
              fetchFocusedLineage(
                  new LineageSeed(request.focusFqn(), request.entityType(), request.focusId()),
                  request.size()),
              false);
    }
    return fetched;
  }

  private FetchedLineage fetchAuthorizedRootLineage() throws IOException {
    RootParticipantsResult participants =
        search.searchRootLineageParticipants(
            MAX_ROOT_PARTICIPANTS, ROOT_PARTICIPANT_RESPONSE_BUDGET_BYTES);
    SearchLineageResult lineage = assembleRootLineage(participants.assets());
    long hydrationBudget = hydrationResponseBudget(participants.responseBytes());
    boolean hydrationTruncated = hydrateMissingRootLineageAssets(lineage, hydrationBudget);
    return new FetchedLineage(lineage, participants.truncated() || hydrationTruncated);
  }

  @VisibleForTesting
  static long hydrationResponseBudget(long participantBytes) {
    return Math.max(ROOT_HYDRATION_MIN_BUDGET_BYTES, MAX_ROOT_RESPONSE_BYTES - participantBytes);
  }

  private static SearchLineageResult assembleRootLineage(List<Map<String, Object>> assets) {
    SearchLineageResult lineage = emptyLineage();
    for (Map<String, Object> asset : assets) {
      addRootParticipant(lineage, asset);
    }
    return lineage;
  }

  private static void addRootParticipant(SearchLineageResult lineage, Map<String, Object> asset) {
    if (asset != null && hasRelationshipIdentity(asset)) {
      String fqn = stringValue(asset, "fullyQualifiedName");
      List<EsLineageData> upstreamEdges = getUpstreamLineageListIfExist(asset);
      RelationshipRef toEntity = getRelationshipRef(asset);
      asset.remove(UPSTREAM_LINEAGE_FIELD);
      lineage.getNodes().putIfAbsent(fqn, getNodeInformation(asset, null, null, 0));
      addUpstreamEdges(lineage, upstreamEdges, toEntity);
    }
  }

  private static void addUpstreamEdges(
      SearchLineageResult lineage, List<EsLineageData> upstreamEdges, RelationshipRef toEntity) {
    for (EsLineageData edge : upstreamEdges) {
      if (edge != null
          && edge.getFromEntity() != null
          && !nullOrEmpty(edge.getFromEntity().getFullyQualifiedName())) {
        edge.withToEntity(toEntity);
        lineage.getUpstreamEdges().putIfAbsent(lineageEdgeKey(edge), edge);
      }
    }
  }

  /**
   * A focused scene is a page of lineage like the lineage graph's: with a node-level filter it is
   * cut from the whole filtered lineage, at most {@code size} nodes per level. A map counts no
   * children, so the page's cross links are drawn as its other edges.
   */
  private SearchLineageResult fetchFocusedLineage(LineageSeed seed, int size) throws IOException {
    return withCrossLinksAsEdges(
        repository.searchLineage(
            new SearchLineageRequest()
                .withFqn(seed.fqn())
                .withEntityType(seed.entityType())
                .withRootId(seed.id())
                .withUpstreamDepth(request.upstreamDepth())
                .withDownstreamDepth(request.downstreamDepth())
                .withQueryFilter(request.queryFilterJson())
                .withPreservePaths(true)
                .withGraphPage(true)
                .withIncludeDeleted(request.includeDeleted())
                .withLayerSize(size)
                .withIsConnectedVia(isConnectedVia(seed.entityType()))
                .withIncludeSourceFields(
                    getRequiredLineageFields(sourceFieldsForBand(request.band()))),
            request.subjectContext()));
  }

  static SearchLineageResult withCrossLinksAsEdges(SearchLineageResult lineage) {
    if (lineage != null && lineage.getCrossEdges() != null) {
      lineage.getCrossEdges().forEach(downstreamEdgeMap(lineage)::putIfAbsent);
      lineage.setCrossEdges(null);
    }
    return lineage;
  }

  boolean enrichRootSceneAssets(SearchLineageResult lineage) throws IOException {
    if (lineage == null || lineage.getNodes() == null || lineage.getNodes().isEmpty()) {
      return false;
    }
    List<Ref> roots = rootRefs(lineage, request.lens());
    if (roots.isEmpty()) {
      return false;
    }

    String fieldName = rootAssetFieldName(request.lens());
    if (nullOrEmpty(fieldName)) {
      return false;
    }
    RootAssetCounts rootAssetCounts = counts.fetchRootAssetCountsByLens(fieldName);
    if (rootAssetCounts.truncated()) {
      LOG.warn(
          "Lineage scene root aggregation exceeded its bucket limit for lens field {}", fieldName);
    }
    if (request.band() == LineageBand.LAYER && !request.requiresEntityAuthorization()) {
      for (Ref root : roots) {
        Map<String, Integer> counts =
            rootAssetCounts.counts().getOrDefault(normalizedKey(root.fqn()), Map.of());
        for (String entityType : ROOT_ASSET_ENTITY_TYPES) {
          int count = counts.getOrDefault(normalizedKey(entityType), 0);
          if (count > 0) {
            lineage
                .getNodes()
                .putIfAbsent(
                    syntheticCountFqn(root, entityType),
                    new NodeInformation()
                        .withEntity(syntheticCountEntity(root, request.lens(), entityType, count)));
          }
        }
      }
      return rootAssetCounts.truncated();
    }

    int remainingBudget = Math.max(1, request.size() + 1);
    int totalMatchingAssets = 0;
    List<IOTask<SearchRootAssetsResult>> tasks = new ArrayList<>();
    for (Ref root : roots) {
      Map<String, Integer> counts =
          rootAssetCounts.counts().getOrDefault(normalizedKey(root.fqn()), Map.of());
      for (String entityType : ROOT_ASSET_ENTITY_TYPES) {
        int count = counts.getOrDefault(normalizedKey(entityType), 0);
        totalMatchingAssets += count;
        if (count <= 0 || remainingBudget <= 0) {
          continue;
        }
        int fetchSize = Math.min(Math.min(ROOT_ASSET_PAGE_SIZE, count), remainingBudget);
        remainingBudget -= fetchSize;
        tasks.add(() -> search.searchRootAssets(fieldName, root.fqn(), entityType, fetchSize));
      }
    }

    int fetchedAssets = 0;
    for (SearchRootAssetsResult searchResult :
        runBounded(tasks, FOCUSED_CHILD_LINEAGE_PARALLELISM)) {
      for (Map<String, Object> asset : searchResult.assets()) {
        String fqn = stringValue(asset, "fullyQualifiedName");
        if (!nullOrEmpty(fqn) && !SERVICE_ENTITY_TYPES.contains(stringValue(asset, "entityType"))) {
          lineage.getNodes().putIfAbsent(fqn, new NodeInformation().withEntity(asset));
          fetchedAssets++;
        }
      }
    }
    return rootAssetCounts.truncated() || totalMatchingAssets > fetchedAssets;
  }

  FocusedAssetsResult enrichFocusedSceneAssets(SearchLineageResult lineage) throws IOException {
    if (lineage == null || lineage.getNodes() == null) {
      return new FocusedAssetsResult(List.of(), false);
    }
    String fieldName = focusedAssetFieldName(request.entityType());
    if (nullOrEmpty(fieldName)) {
      return new FocusedAssetsResult(List.of(), false);
    }
    if (DATABASE_FQN_KEYWORD_FIELD.equals(fieldName) && !search.isDatabaseKeywordFieldMapped()) {
      logDatabaseReindexRequired();
      return new FocusedAssetsResult(List.of(), false);
    }

    FocusedAssets assets = new FocusedAssets(lineage, Math.max(1, request.size() + 1));
    assets.add(
        search.searchFocusedAssets(
            fieldName, request.focusFqn(), assets.remaining, UPSTREAM_LINEAGE_DOC_ID_FIELD));
    if (assets.remaining > 0) {
      enrichFocusedFeeders(assets);
    }
    if (assets.remaining > 0) {
      assets.add(
          search.searchFocusedAssets(
              fieldName, request.focusFqn(), assets.remaining + assets.seedsByFqn.size(), null));
    }
    return assets.result();
  }

  private void enrichFocusedFeeders(FocusedAssets assets) throws IOException {
    SearchRootAssetsResult feederHits =
        search.searchFeederDocuments(request.focusFqn(), assets.remaining * 4);
    assets.sampled |= feederHits.total() > feederHits.assets().size();
    List<String> feederFqns = feederChildFqns(feederHits.assets(), request.focusFqn());
    if (!feederFqns.isEmpty()) {
      assets.add(
          search.searchAssetsByTerms(
              ENTITY_FQN_FIELD,
              feederFqns.stream().map(LineageSceneSearch::normalizedKey).toList(),
              DATA_ASSET_SEARCH_ALIAS,
              assets.remaining));
    }
  }

  private static int addFocusedAssets(
      SearchLineageResult lineage,
      Map<String, LineageSeed> seedsByFqn,
      List<Map<String, Object>> assets,
      int limit) {
    int added = 0;
    for (Map<String, Object> asset : assets) {
      String fqn = stringValue(asset, "fullyQualifiedName");
      String assetEntityType = stringValue(asset, "entityType");
      if (nullOrEmpty(fqn)
          || SERVICE_ENTITY_TYPES.contains(assetEntityType)
          || seedsByFqn.containsKey(fqn)) {
        continue;
      }
      lineage.getNodes().putIfAbsent(fqn, new NodeInformation().withEntity(asset));
      seedsByFqn.put(
          fqn, new LineageSeed(fqn, assetEntityType, LineageHydrator.uuidValue(asset.get("id"))));
      added++;
      if (added >= limit) {
        break;
      }
    }
    return added;
  }

  private static List<String> feederChildFqns(List<Map<String, Object>> assets, String focusFqn) {
    Set<String> fqns = new LinkedHashSet<>();
    String childPrefix = focusFqn + ".";
    for (Map<String, Object> asset : assets) {
      for (Map<String, Object> upstream : listValue(asset, "upstreamLineage")) {
        Map<String, Object> fromEntity = mapValue(upstream.get("fromEntity"));
        String fqn = stringValue(fromEntity, "fullyQualifiedName");
        if (!nullOrEmpty(fqn) && fqn.startsWith(childPrefix)) {
          fqns.add(fqn);
        }
      }
    }
    return new ArrayList<>(fqns);
  }

  boolean enrichFocusedChildLineage(SearchLineageResult lineage, List<LineageSeed> lineageSeeds)
      throws IOException {
    List<LineageSeed> seeds =
        lineageSeeds.stream()
            .filter(seed -> !nullOrEmpty(seed.fqn()) && !nullOrEmpty(seed.entityType()))
            .limit(FOCUSED_CHILD_LINEAGE_LOOKUP_LIMIT)
            .toList();
    if (seeds.isEmpty()) {
      return false;
    }
    List<IOTask<SearchLineageResult>> tasks =
        seeds.stream()
            .map(
                seed ->
                    bestEffortTask(
                        "child lineage for " + seed.entityType() + " " + seed.fqn(),
                        () -> fetchFocusedLineage(seed, FOCUSED_CHILD_LINEAGE_SIZE)))
            .toList();
    List<SearchLineageResult> results = runBounded(tasks, FOCUSED_CHILD_LINEAGE_PARALLELISM);
    for (SearchLineageResult childLineage : results) {
      mergeLineage(lineage, childLineage);
    }
    return results.size() < seeds.size() || lineageSeeds.size() > seeds.size();
  }

  private static void mergeLineage(SearchLineageResult target, SearchLineageResult source) {
    if (target == null || source == null) {
      return;
    }
    nodeMap(target).putAll(nodeMap(source));
    upstreamEdgeMap(target).putAll(upstreamEdgeMap(source));
    downstreamEdgeMap(target).putAll(downstreamEdgeMap(source));
  }

  @VisibleForTesting
  boolean hydrateMissingRootLineageAssets(SearchLineageResult lineage, long remainingResponseBytes)
      throws IOException {
    List<String> missing = missingRootLineageFqns(lineage);
    boolean truncated = false;
    if (!missing.isEmpty()) {
      BoundedAssetsResult hydrated =
          search.searchAssetsByTermsBounded(
              ENTITY_FQN_FIELD,
              missing.stream().map(LineageSceneSearch::normalizedKey).toList(),
              DATA_ASSET_SEARCH_ALIAS,
              hydrationBatchSize(),
              remainingResponseBytes);
      addHydratedNodes(lineage, hydrated.assets());
      truncated = hydrated.truncated();
    }
    return truncated;
  }

  private int hydrationBatchSize() {
    return request.band() == LineageBand.FIELD
        ? FIELD_ROOT_LINEAGE_HYDRATION_BATCH_SIZE
        : ROOT_LINEAGE_HYDRATION_BATCH_SIZE;
  }

  private static List<String> missingRootLineageFqns(SearchLineageResult lineage) {
    Set<String> missingFqns = new LinkedHashSet<>();
    for (EsLineageData edge : allEdges(lineage)) {
      addEdgeEndpointFqn(missingFqns, edge.getFromEntity());
      addEdgeEndpointFqn(missingFqns, edge.getToEntity());
    }
    missingFqns.removeAll(nodeMap(lineage).keySet());
    return new ArrayList<>(missingFqns);
  }

  private static void addEdgeEndpointFqn(Set<String> fqns, RelationshipRef endpoint) {
    if (endpoint != null && !nullOrEmpty(endpoint.getFullyQualifiedName())) {
      fqns.add(endpoint.getFullyQualifiedName());
    }
  }

  private static void addHydratedNodes(
      SearchLineageResult lineage, List<Map<String, Object>> assets) {
    for (Map<String, Object> asset : assets) {
      String fqn = stringValue(asset, "fullyQualifiedName");
      if (!nullOrEmpty(fqn)) {
        nodeMap(lineage).putIfAbsent(fqn, new NodeInformation().withEntity(asset));
      }
    }
  }

  private static Map<String, NodeInformation> nodeMap(SearchLineageResult lineage) {
    if (lineage.getNodes() == null) {
      lineage.setNodes(new LinkedHashMap<>());
    }
    return lineage.getNodes();
  }

  static Map<String, EsLineageData> upstreamEdgeMap(SearchLineageResult lineage) {
    if (lineage.getUpstreamEdges() == null) {
      lineage.setUpstreamEdges(new LinkedHashMap<>());
    }
    return lineage.getUpstreamEdges();
  }

  private static Map<String, EsLineageData> downstreamEdgeMap(SearchLineageResult lineage) {
    if (lineage.getDownstreamEdges() == null) {
      lineage.setDownstreamEdges(new LinkedHashMap<>());
    }
    return lineage.getDownstreamEdges();
  }

  private static List<Ref> rootRefs(SearchLineageResult lineage, LineageLens lens) {
    Map<String, Ref> refs = new LinkedHashMap<>();
    for (NodeInformation nodeInformation : lineage.getNodes().values()) {
      if (nodeInformation == null || nodeInformation.getEntity() == null) {
        continue;
      }
      SceneAsset asset = toAsset(nodeInformation.getEntity());
      lensRef(asset, lens)
          .filter(ref -> !nullOrEmpty(ref.fqn()))
          .ifPresent(ref -> refs.putIfAbsent(ref.fqn(), ref));
    }
    return new ArrayList<>(refs.values());
  }

  private static final class FocusedAssets {
    private final SearchLineageResult lineage;
    private final Map<String, LineageSeed> seedsByFqn = new LinkedHashMap<>();
    private int remaining;
    private boolean sampled;

    private FocusedAssets(SearchLineageResult lineage, int limit) {
      this.lineage = lineage;
      this.remaining = limit;
    }

    private void add(SearchRootAssetsResult result) {
      remaining -= addFocusedAssets(lineage, seedsByFqn, result.assets(), remaining);
      sampled |= result.total() > result.assets().size();
    }

    private FocusedAssetsResult result() {
      return new FocusedAssetsResult(
          List.copyOf(seedsByFqn.values()),
          sampled || remaining == 0 || seedsByFqn.size() > FOCUSED_CHILD_LINEAGE_LOOKUP_LIMIT);
    }
  }

  record LoadedScene(SearchLineageResult lineage, boolean sampled) {}

  record FetchedLineage(SearchLineageResult lineage, boolean sampled) {}

  /** A lineage root to walk from; the id pins it when other documents share its FQN. */
  record LineageSeed(String fqn, String entityType, UUID id) {}

  record FocusedAssetsResult(List<LineageSeed> seeds, boolean sampled) {}
}
