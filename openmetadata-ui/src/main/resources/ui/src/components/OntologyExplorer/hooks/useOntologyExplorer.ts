/*
 *  Copyright 2024 Collate.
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

import { isAxiosError } from 'axios';
import { isEqual } from 'lodash';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { EntityType, TabSpecificField } from '../../../enums/entity.enum';
import { OntologySummary as OntologySummaryResponse } from '../../../generated/api/data/ontologySummary';
import { Glossary } from '../../../generated/entity/data/glossary';
import { GlossaryTerm } from '../../../generated/entity/data/glossaryTerm';
import { Metric } from '../../../generated/entity/data/metric';
import { RelationshipType } from '../../../generated/entity/data/relationshipType';
import { EntityReference } from '../../../generated/entity/type';
import { EntityData } from '../../../pages/TasksPage/TasksPage.interface';
import { queryClient } from '../../../queryClient';
import {
  getGlossaryTermAssets,
  getGlossaryTermsAssetCounts,
  getGlossaryTermsByIds,
  getOntologyDataGraph,
  getOntologySummary,
} from '../../../rest/glossaryAPI';
import { listRelationshipTypes } from '../../../rest/ontologyAPI';
import {
  cancelOntologyGraphRequests,
  invalidateOntologyGraph,
  ontologyGlossaryPageQuery,
  ontologyMetricsQuery,
  ontologyTermPageQuery,
  ontologyTermsByIdsQuery,
  ontologyTermSearchQuery,
} from '../../../rest/queries/ontologyGraphQuery';
import {
  checkRdfEnabled,
  downloadGlossaryOntology,
} from '../../../rest/rdfAPI';
import {
  getEntityDetailsPath,
  getGlossaryTermDetailsPath,
} from '../../../utils/RouterUtils';
import { showErrorToast } from '../../../utils/ToastUtils';
import {
  DATA_MODE_ASSET_LOAD_PAGE_SIZE,
  DATA_MODE_ASSET_MAX_LOAD,
  DATA_MODE_ASSET_PREVIEW_SIZE,
  DATA_MODE_CONNECTED_TERM_LIMIT,
  DATA_MODE_EDGE_LIMIT,
  DATA_MODE_MAX_RENDER_COUNT,
  DATA_MODE_SEED_PAGE_SIZE,
  DEFAULT_GLOSSARY_TERM_RELATION_TYPES_FALLBACK,
  GLOSSARY_TERM_ASSET_COUNT_FETCH_CONCURRENCY,
  LayoutType,
  ONTOLOGY_HEALTH_PREVIEW_SIZE,
  ONTOLOGY_TERMS_PAGE_SIZE,
  withoutOntologyAutocompleteAll,
} from '../OntologyExplorer.constants';
import {
  ExplorationMode,
  GraphFilters,
  GraphSettings,
  GraphViewMode,
  OntologyEdge,
  OntologyExplorerProps,
  OntologyGraphData,
  OntologyGraphHandle,
  OntologyNode,
} from '../OntologyExplorer.interface';
import {
  ASSET_BINDING_EDGE_KIND,
  ASSET_NODE_TYPE,
  ASSET_RELATION_TYPE,
  buildGraphFromAllTerms,
  buildGraphFromOntologyData,
  getScopedTermNodes,
  isTermNode,
  isValidUUID,
  mergeMetricsIntoGraph,
  METRIC_NODE_TYPE,
} from '../utils/graphBuilders';
import {
  getOntologyHealthSummary,
  resolveOntologyTermLabel,
} from '../utils/ontologyHealth';
import { useOntologyGraphDerived } from './useOntologyGraphDerived';
const MODEL_TERM_FIELDS = [
  TabSpecificField.RELATED_TERMS,
  TabSpecificField.CHILDREN,
  TabSpecificField.PARENT,
  TabSpecificField.OWNERS,
];

const DATA_MODE_TERM_FIELDS = [TabSpecificField.PARENT];

const SCROLL_LOAD_MORE_COOLDOWN_MS = 2000;

const toPartialGlossaryState = (
  glossary: Glossary,
  nextCursor?: string
): { glossary: Glossary; afterCursor: string } | null =>
  nextCursor ? { glossary, afterCursor: nextCursor } : null;

export const DEFAULT_SETTINGS: GraphSettings = {
  layout: LayoutType.Hierarchical,
  showEdgeLabels: true,
};

export const DEFAULT_FILTERS: GraphFilters = {
  viewMode: 'overview',
  glossaryIds: [],
  relationTypes: [],
  showIsolatedNodes: true,
  showCrossGlossaryOnly: false,
  searchQuery: '',
};

export interface UseOntologyExplorerOptions {
  scope: OntologyExplorerProps['scope'];
  entityId?: string;
  glossaryId?: string;
  termGlossaryId?: string;
  onStatsChange?: (items: string[]) => void;
  onLoadingChange?: (loading: boolean) => void;
}

const resolveScopedGlossaryId = (
  scope: OntologyExplorerProps['scope'],
  glossaryId: string | undefined,
  termGlossaryId: string | undefined
): string | undefined => {
  if (scope === 'glossary') {
    return glossaryId;
  }
  if (scope === 'term') {
    return termGlossaryId;
  }

  return undefined;
};

interface OntologyModelTarget {
  glossaryId?: string;
  termId?: string;
  searchQuery?: string;
}

interface OntologyModelLoadResult {
  graphData: OntologyGraphData | null;
  glossaries: Glossary[];
  isGlossaryListComplete: boolean;
  metrics: Metric[];
  searchMatchIds: string[] | null;
}

interface DataModeLoadResult {
  graphData: OntologyGraphData;
  nextOffset: number;
  termCounts: Record<string, number>;
  total: number;
}

// A stopped load cancels its in-flight requests (cancelOntologyGraphRequests);
// a step that was already answered from the cache stops here instead, so
// leaving the page never starts another request.
function stopIfAborted(signal?: AbortSignal): void {
  if (signal?.aborted) {
    throw new DOMException('Ontology graph load aborted', 'AbortError');
  }
}

async function fetchAllTermsForGlossary(
  glossary: Glossary,
  signal?: AbortSignal
): Promise<GlossaryTerm[]> {
  const maxRenderedTerms = 1500;
  const terms: GlossaryTerm[] = [];
  let after: string | undefined;
  do {
    try {
      const response = await queryClient.fetchQuery(
        ontologyTermPageQuery({
          glossary: glossary.id,
          fields: [
            TabSpecificField.RELATED_TERMS,
            TabSpecificField.CHILDREN,
            TabSpecificField.PARENT,
            TabSpecificField.OWNERS,
          ],
          limit: ONTOLOGY_TERMS_PAGE_SIZE,
          after,
        })
      );
      stopIfAborted(signal);
      terms.push(...response.data);
      after = response.paging?.after;
    } catch (error) {
      if (signal?.aborted) {
        throw error;
      }

      break;
    }
  } while (after && terms.length < maxRenderedTerms);

  return terms.slice(0, maxRenderedTerms);
}

async function fetchAllGlossariesPaginated(signal?: AbortSignal): Promise<{
  glossaries: Glossary[];
  complete: boolean;
}> {
  const collected: Glossary[] = [];
  let afterCursor: string | undefined;
  let pages = 0;
  const MAX_SAFE_PAGES = 500;
  do {
    try {
      const response = await queryClient.fetchQuery(
        ontologyGlossaryPageQuery(afterCursor)
      );
      stopIfAborted(signal);
      collected.push(...response.data);
      afterCursor = response.paging?.after;
      pages += 1;
    } catch (error) {
      if (signal?.aborted) {
        throw error;
      }

      return { glossaries: collected, complete: false };
    }
  } while (afterCursor && pages < MAX_SAFE_PAGES);

  return { glossaries: collected, complete: true };
}

interface NeighbourHydrationOptions {
  /** Ids already drawn, which need no fetch. */
  knownIds?: ReadonlySet<string>;
  /**
   * Set when the graph pages through one glossary: its own terms arrive on
   * later pages, so only related terms from other glossaries are fetched.
   */
  scopedGlossaryFqn?: string;
}

function collectMissingNeighbourIds(
  terms: GlossaryTerm[],
  loadedIds: Set<string>,
  scopedGlossaryFqn?: string
): string[] {
  const missingIds = new Set<string>();
  const addIfMissing = (id?: string) => {
    if (id && !loadedIds.has(id)) {
      missingIds.add(id);
    }
  };
  const isOutsideScope = (fqn?: string) =>
    !scopedGlossaryFqn || !fqn?.startsWith(`${scopedGlossaryFqn}.`);
  for (const term of terms) {
    term.relatedTerms?.forEach((relation) => {
      if (isOutsideScope(relation.term?.fullyQualifiedName)) {
        addIfMissing(relation.term?.id);
      }
    });
    if (!scopedGlossaryFqn) {
      term.children?.forEach((child) => addIfMissing(child.id));
      addIfMissing(term.parent?.id);
    }
  }

  return Array.from(missingIds);
}

function ontologyAssetNode(asset: EntityReference): OntologyNode {
  const label =
    asset.displayName ?? asset.name ?? asset.fullyQualifiedName ?? asset.id;

  return {
    id: asset.id,
    description: asset.description,
    entityRef: asset,
    fullyQualifiedName: asset.fullyQualifiedName,
    label,
    originalLabel: label,
    serviceLabel: asset.type,
    type: ASSET_NODE_TYPE,
  };
}

// Adds the direct neighbours (related terms, children, parent) of the loaded
// terms, up to one page per call, so their edges can be drawn. Neighbours are
// fetched without their own relations: following those transitively pulled
// the whole catalogue into the graph on dense ontologies.
async function hydrateNeighbourTerms(
  terms: GlossaryTerm[],
  signal?: AbortSignal,
  { knownIds, scopedGlossaryFqn }: NeighbourHydrationOptions = {}
): Promise<void> {
  const loadedIds = new Set([
    ...(knownIds ?? []),
    ...terms.map((term) => term.id ?? ''),
  ]);
  const missingIds = collectMissingNeighbourIds(
    terms,
    loadedIds,
    scopedGlossaryFqn
  ).slice(0, ONTOLOGY_TERMS_PAGE_SIZE);
  if (missingIds.length > 0) {
    try {
      const neighbours = await queryClient.fetchQuery(
        ontologyTermsByIdsQuery(missingIds, [TabSpecificField.OWNERS])
      );
      stopIfAborted(signal);
      terms.push(...neighbours);
    } catch (error) {
      if (signal?.aborted) {
        throw error;
      }
    }
  }
}

const mergeIncomingGraphResults = (
  prev: OntologyGraphData | null,
  results: OntologyGraphData[]
): OntologyGraphData => {
  const base = prev ?? { nodes: [], edges: [] };
  const existingEdgeKeys = new Set(
    base.edges.map(
      (e) => `${e.from}-${e.to}-${e.relationType}-${e.edgeKind ?? ''}`
    )
  );
  const newNodes = [...base.nodes];
  const newEdges = [...base.edges];
  const nodeIndexes = new Map(newNodes.map((node, index) => [node.id, index]));

  results.forEach((result) => {
    result.nodes.forEach((node) => {
      const existingIndex = nodeIndexes.get(node.id);
      if (existingIndex === undefined) {
        nodeIndexes.set(node.id, newNodes.length);
        newNodes.push(node);
      } else if (
        node.isDataModeSeed &&
        !newNodes[existingIndex].isDataModeSeed
      ) {
        newNodes[existingIndex] = {
          ...newNodes[existingIndex],
          ...node,
          isDataModeSeed: true,
        };
      }
    });
    result.edges.forEach((e) => {
      const key = `${e.from}-${e.to}-${e.relationType}-${e.edgeKind ?? ''}`;
      if (!existingEdgeKeys.has(key)) {
        newEdges.push(e);
        existingEdgeKeys.add(key);
      }
    });
  });

  return { nodes: newNodes, edges: newEdges };
};

const mergeLoadMorePage = (
  prev: OntologyGraphData | null,
  newPageData: OntologyGraphData
): OntologyGraphData => {
  if (!prev) {
    return newPageData;
  }
  const existingNodeIds = new Set(prev.nodes.map((n) => n.id));
  const existingEdgeKeys = new Set(
    prev.edges.map((e) => `${e.from}-${e.to}-${e.relationType}`)
  );

  return {
    ...prev,
    nodes: [
      ...prev.nodes,
      ...newPageData.nodes.filter((n) => !existingNodeIds.has(n.id)),
    ],
    edges: [
      ...prev.edges,
      ...newPageData.edges.filter(
        (e) => !existingEdgeKeys.has(`${e.from}-${e.to}-${e.relationType}`)
      ),
    ],
  };
};

export function useOntologyExplorer({
  scope,
  entityId,
  glossaryId,
  termGlossaryId,
  onStatsChange,
  onLoadingChange,
}: UseOntologyExplorerOptions) {
  const { t } = useTranslation();
  const graphRef = useRef<OntologyGraphHandle | null>(null);

  // --- State ---

  const [loading, setLoading] = useState(true);
  const [fetchError, setFetchError] = useState(false);
  const [isLoadingMore, setIsLoadingMore] = useState(false);
  const [graphData, setGraphData] = useState<OntologyGraphData | null>(null);
  const [assetGraphData, setAssetGraphData] =
    useState<OntologyGraphData | null>(null);
  const [selectedNode, setSelectedNode] = useState<OntologyNode | null>(null);
  const [expandedTermIds, setExpandedTermIds] = useState<Set<string>>(
    new Set()
  );
  const [loadingTermIds, setLoadingTermIds] = useState<Set<string>>(new Set());
  const [rdfEnabled, setRdfEnabled] = useState<boolean | null>(null);
  const [dataSource, setDataSource] = useState<'rdf' | 'database'>('database');
  const [relationTypes, setRelationTypes] = useState<RelationshipType[]>([]);
  const [glossaries, setGlossaries] = useState<Glossary[]>([]);
  const [settings, setSettings] = useState<GraphSettings>(DEFAULT_SETTINGS);
  const [filters, setFilters] = useState<GraphFilters>(DEFAULT_FILTERS);
  const [explorationMode, setExplorationMode] =
    useState<ExplorationMode>('model');
  const [termAssetCounts, setTermAssetCounts] = useState<
    Record<string, number>
  >({});
  const [hasMoreTerms, setHasMoreTerms] = useState(false);
  const [searchMatchIds, setSearchMatchIds] = useState<string[] | null>(null);
  const loadedSearchQueryRef = useRef('');
  const [glossaryListComplete, setGlossaryListComplete] = useState(false);
  const [dataModeRefreshKey, setDataModeRefreshKey] = useState(0);
  const [dataModeNextOffset, setDataModeNextOffset] = useState(0);
  const [dataModeTotalTermCount, setDataModeTotalTermCount] = useState(0);
  const [ontologySummary, setOntologySummary] =
    useState<OntologySummaryResponse>();
  const [isOntologySummaryUnavailable, setIsOntologySummaryUnavailable] =
    useState(false);
  const [isolatedTermDetails, setIsolatedTermDetails] = useState<
    GlossaryTerm[]
  >([]);

  // --- Refs ---

  const graphDataRef = useRef<OntologyGraphData | null>(null);
  const explorationModeRef = useRef<ExplorationMode>('model');
  const filterFetchedGlossariesRef = useRef<Set<string>>(new Set());
  // Metrics are only projected onto terms already in the graph, so every later
  // model-graph expansion must re-run the projection with the same list.
  const metricsRef = useRef<Metric[]>([]);

  // Saves the model-mode graph when global data mode overwrites graphData so
  // it can be restored when the user switches back to model mode.
  const savedModelGraphRef = useRef<OntologyGraphData | null>(null);
  const isInGlobalDataModeRef = useRef(false);

  const assetFetchControllers = useRef<Map<string, AbortController>>(new Map());
  const pendingGlossariesRef = useRef<Glossary[]>([]);
  const partialGlossaryRef = useRef<{
    glossary: Glossary;
    afterCursor: string;
  } | null>(null);
  const isLoadingMoreRef = useRef(false);
  const lastLoadMoreCompletedRef = useRef(0);
  const modelLoadGenerationRef = useRef(0);
  // Owned by the latest model load; aborted when a newer load starts or the
  // explorer unmounts, so leaving the page stops its term-page and byIds loops.
  const modelLoadAbortRef = useRef<AbortController | null>(null);

  const modelFiltersRef = useRef<GraphFilters>(DEFAULT_FILTERS);
  const dataFiltersRef = useRef<GraphFilters>({ ...DEFAULT_FILTERS });
  const dataModeInitialLoadUsesSpinnerRef = useRef(false);
  const dataModeAbortGenRef = useRef(0);
  const hasEnteredDataModeRef = useRef(false);

  useEffect(() => {
    graphDataRef.current = graphData;
  }, [graphData]);

  useEffect(() => {
    explorationModeRef.current = explorationMode;
  }, [explorationMode]);

  const glossariesRef = useRef<Glossary[]>(glossaries);
  glossariesRef.current = glossaries;

  const {
    combinedGraphData,
    filteredGraphData,
    hierarchyGraphData,
    graphDataToShow,
    hierarchyBakedPositions,
    graphSearchHighlight,
    glossaryColorMap,
    statsItems,
    isHierarchyView,
    exportableGlossaryId,
    exportableGlossaryName,
  } = useOntologyGraphDerived({
    graphData,
    assetGraphData,
    loadingTermIds,
    termAssetCounts,
    filters,
    explorationMode,
    glossaries,
    relationTypes,
    settings,
    scope,
    entityId,
    glossaryId,
    termGlossaryId,
    dataSource,
    searchMatchIds,
  });

  const loadedTermCount = useMemo(
    () =>
      (graphData?.nodes ?? []).filter(
        (node) =>
          isTermNode(node) &&
          (!glossaryId || node.glossaryId === glossaryId) &&
          (explorationMode !== 'data' || node.isDataModeSeed)
      ).length,
    [explorationMode, glossaryId, graphData]
  );

  const totalTermCount = useMemo(() => {
    if (glossaryId) {
      return glossaries.find((g) => g.id === glossaryId)?.termCount;
    }

    return glossaryListComplete
      ? glossaries.reduce((acc, g) => acc + (g.termCount ?? 0), 0)
      : undefined;
  }, [glossaries, glossaryId, glossaryListComplete]);
  const hasMoreDataTerms =
    explorationMode === 'data' &&
    dataModeNextOffset <
      Math.min(dataModeTotalTermCount, DATA_MODE_MAX_RENDER_COUNT) &&
    loadedTermCount < DATA_MODE_MAX_RENDER_COUNT;

  // --- Data fetching callbacks ---

  const fetchTermAssetCounts = useCallback(
    async (
      termNodes: OntologyNode[],
      glossaryFilterIds: string[],
      append = false
    ) => {
      if (termNodes.length === 0) {
        if (!append) {
          setTermAssetCounts({});
        }

        return;
      }

      try {
        const scopedGlossaryId = resolveScopedGlossaryId(
          scope,
          glossaryId,
          termGlossaryId
        );
        const termGlossaryIds = new Set(
          termNodes
            .map((termNode) => termNode.glossaryId)
            .filter((id): id is string => Boolean(id))
        );
        let requestedGlossaryIds: string[] = [];
        if (scopedGlossaryId) {
          requestedGlossaryIds = [scopedGlossaryId];
        } else if (glossaryFilterIds.length > 0) {
          requestedGlossaryIds = glossaryFilterIds.filter((id) =>
            termGlossaryIds.has(id)
          );
        }
        const glossaryFqnsToFetch = requestedGlossaryIds
          .map(
            (id) =>
              glossaries.find((glossary) => glossary.id === id)
                ?.fullyQualifiedName
          )
          .filter((fqn): fqn is string => Boolean(fqn));

        const mergedResponse: Record<string, number> = {};
        if (glossaryFqnsToFetch.length > 0) {
          const { length } = glossaryFqnsToFetch;
          const batchSize = GLOSSARY_TERM_ASSET_COUNT_FETCH_CONCURRENCY;
          for (let i = 0; i < length; i += batchSize) {
            const batch = glossaryFqnsToFetch.slice(i, i + batchSize);
            const responses = await Promise.all(
              batch.map((fqn) => getGlossaryTermsAssetCounts(fqn))
            );
            responses.forEach((response) => {
              Object.assign(mergedResponse, response);
            });
          }
        } else {
          Object.assign(mergedResponse, await getGlossaryTermsAssetCounts());
        }

        const counts: Record<string, number> = {};
        termNodes.forEach((termNode) => {
          const lookupKeys = [
            termNode.fullyQualifiedName,
            termNode.originalLabel,
            termNode.label,
          ].filter((key): key is string => Boolean(key));
          const matchedKey = lookupKeys.find((key) => key in mergedResponse);
          if (matchedKey) {
            counts[termNode.id] = mergedResponse[matchedKey];
          }
        });

        if (append) {
          setTermAssetCounts((prev) => ({ ...prev, ...counts }));
        } else {
          setTermAssetCounts(counts);
        }
      } catch {
        if (!append) {
          setTermAssetCounts({});
        }
      }
    },
    [scope, glossaryId, termGlossaryId, glossaries]
  );

  const appendTermAssetsForTerm = useCallback(
    async (termNode: OntologyNode, pageSize: number, fromOffset = 0) => {
      if (!isTermNode(termNode)) {
        return;
      }

      assetFetchControllers.current.get(termNode.id)?.abort();
      const controller = new AbortController();
      assetFetchControllers.current.set(termNode.id, controller);

      setLoadingTermIds((prev) => new Set(prev).add(termNode.id));

      const size = Math.min(DATA_MODE_ASSET_MAX_LOAD, Math.max(1, pageSize));

      try {
        const response = await getGlossaryTermAssets(
          termNode.id,
          size,
          fromOffset,
          controller.signal
        );

        if (controller.signal.aborted) {
          return;
        }

        const newAssetNodes = response.data.map(ontologyAssetNode);
        const newEdges: OntologyEdge[] = newAssetNodes.map((assetNode) => ({
          from: assetNode.id,
          to: termNode.id,
          label: t('label.tagged-with'),
          relationType: ASSET_RELATION_TYPE,
          edgeKind: ASSET_BINDING_EDGE_KIND,
        }));
        setTermAssetCounts((previous) => ({
          ...previous,
          [termNode.id]: response.paging.total,
        }));

        setAssetGraphData((prev) => {
          const prevNodes = prev?.nodes ?? [];
          const prevEdges = prev?.edges ?? [];
          const nodeIds = new Set(prevNodes.map((n) => n.id));
          const edgeKeys = new Set(
            prevEdges.map((e) => `${e.from}-${e.to}-${e.relationType}`)
          );
          const mergedNodes = [...prevNodes];
          const mergedEdges = [...prevEdges];

          newAssetNodes.forEach((n) => {
            if (!nodeIds.has(n.id)) {
              mergedNodes.push(n);
              nodeIds.add(n.id);
            }
          });
          newEdges.forEach((e) => {
            const key = `${e.from}-${e.to}-${e.relationType}`;
            if (!edgeKeys.has(key)) {
              mergedEdges.push(e);
              edgeKeys.add(key);
            }
          });

          return { nodes: mergedNodes, edges: mergedEdges };
        });
      } catch (error) {
        if (!controller.signal.aborted) {
          showErrorToast(
            isAxiosError(error) ? error : String(error),
            t('server.entity-fetch-error')
          );
        }
      } finally {
        if (!controller.signal.aborted) {
          setLoadingTermIds((prev) => {
            const next = new Set(prev);
            next.delete(termNode.id);

            return next;
          });
        }
        if (assetFetchControllers.current.get(termNode.id) === controller) {
          assetFetchControllers.current.delete(termNode.id);
        }
      }
    },
    [t]
  );

  const fetchVisibleMetrics = useCallback(async (): Promise<Metric[]> => {
    const response = await queryClient.fetchQuery(ontologyMetricsQuery);

    return response.data;
  }, []);

  const fetchTermsForGlossary = useCallback(
    async (
      glossary: Glossary,
      afterCursor?: string,
      fields: TabSpecificField[] = MODEL_TERM_FIELDS,
      signal?: AbortSignal,
      limit = ONTOLOGY_TERMS_PAGE_SIZE
    ): Promise<{ terms: GlossaryTerm[]; nextCursor?: string }> => {
      try {
        const response = await queryClient.fetchQuery(
          ontologyTermPageQuery({
            glossary: glossary.id,
            fields,
            limit,
            after: afterCursor,
          })
        );
        stopIfAborted(signal);

        return { terms: response.data, nextCursor: response.paging?.after };
      } catch (error) {
        if (signal?.aborted) {
          throw error;
        }

        return { terms: [] };
      }
    },
    []
  );

  const loadNextTermPage = useCallback(
    async (glossaryList?: Glossary[]): Promise<GlossaryTerm[]> => {
      if (glossaryList) {
        pendingGlossariesRef.current = [...glossaryList];
        partialGlossaryRef.current = null;
      }

      const signal = modelLoadAbortRef.current?.signal;
      const isDataMode = explorationModeRef.current === 'data';
      const fieldsToFetch = isDataMode
        ? DATA_MODE_TERM_FIELDS
        : MODEL_TERM_FIELDS;
      const accumulated: GlossaryTerm[] = [];

      if (partialGlossaryRef.current) {
        const { glossary, afterCursor } = partialGlossaryRef.current;
        const { terms, nextCursor } = await fetchTermsForGlossary(
          glossary,
          afterCursor,
          fieldsToFetch,
          signal
        );
        accumulated.push(...terms);
        partialGlossaryRef.current = toPartialGlossaryState(
          glossary,
          nextCursor
        );
      }

      while (
        accumulated.length < ONTOLOGY_TERMS_PAGE_SIZE &&
        pendingGlossariesRef.current.length > 0
      ) {
        const glossary = pendingGlossariesRef.current.shift();
        if (!glossary) {
          break;
        }
        const { terms, nextCursor } = await fetchTermsForGlossary(
          glossary,
          undefined,
          fieldsToFetch,
          signal,
          ONTOLOGY_TERMS_PAGE_SIZE - accumulated.length
        );
        accumulated.push(...terms);
        if (nextCursor) {
          partialGlossaryRef.current = { glossary, afterCursor: nextCursor };

          break;
        }
      }

      setHasMoreTerms(
        pendingGlossariesRef.current.length > 0 ||
          partialGlossaryRef.current !== null
      );

      // A glossary's graph never pages in other glossaries, so their related
      // terms are fetched here or those edges would never be drawn.
      if (!isDataMode && scope === 'glossary') {
        const scopedGlossary = [
          ...(glossaryList ?? []),
          ...glossariesRef.current,
        ].find((glossary) => glossary.id === glossaryId);
        await hydrateNeighbourTerms(accumulated, signal, {
          knownIds: glossaryList
            ? undefined
            : new Set(graphDataRef.current?.nodes.map((node) => node.id)),
          scopedGlossaryFqn: scopedGlossary?.fullyQualifiedName,
        });
      }

      return accumulated;
    },
    [fetchTermsForGlossary, glossaryId, scope]
  );

  const buildGraphFromAllTermsCb = useCallback(
    (terms: GlossaryTerm[], glossaryList: Glossary[]) =>
      buildGraphFromAllTerms(terms, glossaryList, t),
    [t]
  );

  const loadDataModeTerms = useCallback(
    async (
      glossaryFilterIds: string[],
      offset = 0
    ): Promise<DataModeLoadResult> => {
      const selectedGlossary = glossaries.find((glossary) =>
        glossaryFilterIds.includes(glossary.id)
      );
      const response = await getOntologyDataGraph(
        {
          assetPreviewSize: DATA_MODE_ASSET_PREVIEW_SIZE,
          connectedTermLimit: DATA_MODE_CONNECTED_TERM_LIMIT,
          edgeLimit: DATA_MODE_EDGE_LIMIT,
          limit: DATA_MODE_SEED_PAGE_SIZE,
          offset,
          parent: selectedGlossary?.fullyQualifiedName,
        },
        modelLoadAbortRef.current?.signal
      );
      const termCounts = Object.fromEntries(
        response.clusters.map((cluster) => [
          cluster.term.id,
          cluster.assetCount,
        ])
      );

      return {
        graphData: buildGraphFromOntologyData(response, glossaries, t),
        nextOffset:
          (response.paging.offset ?? offset) +
          (response.paging.limit ?? DATA_MODE_SEED_PAGE_SIZE),
        termCounts,
        total: response.paging.total,
      };
    },
    [glossaries, t]
  );

  const fetchGraphDataFromDatabase = useCallback(
    async (glossaryIdParam?: string, allGlossaries?: Glossary[]) => {
      const glossariesToUse = allGlossaries ?? glossariesRef.current;
      const glossariesToFetch = glossaryIdParam
        ? glossariesToUse.filter((g) => g.id === glossaryIdParam)
        : glossariesToUse;
      const signal = modelLoadAbortRef.current?.signal;

      const CONCURRENCY = 8;
      const allTerms: GlossaryTerm[] = [];
      for (let i = 0; i < glossariesToFetch.length; i += CONCURRENCY) {
        const batch = glossariesToFetch.slice(i, i + CONCURRENCY);
        const results = await Promise.allSettled(
          batch.map((g) => fetchAllTermsForGlossary(g, signal))
        );
        if (signal?.aborted) {
          throw signal.reason;
        }
        results.forEach((r) => {
          if (r.status === 'fulfilled') {
            allTerms.push(...r.value);
          }
        });
      }

      if (glossaryIdParam) {
        await hydrateNeighbourTerms(allTerms, signal);
      }

      return buildGraphFromAllTermsCb(allTerms, glossariesToFetch);
    },
    // Note: glossaries intentionally excluded — allGlossaries param is always passed
    [buildGraphFromAllTermsCb]
  );

  const loadTermNeighbourhood = useCallback(
    async (termId: string): Promise<GlossaryTerm[]> => {
      const signal = modelLoadAbortRef.current?.signal;
      // A copy: the neighbours are appended, and the cached array is shared.
      const terms = [
        ...(await queryClient.fetchQuery(
          ontologyTermsByIdsQuery([termId], MODEL_TERM_FIELDS)
        )),
      ];
      stopIfAborted(signal);
      await hydrateNeighbourTerms(terms, signal);
      pendingGlossariesRef.current = [];
      partialGlossaryRef.current = null;
      setHasMoreTerms(false);

      return terms;
    },
    []
  );

  // Matches come from the server, so the search finds terms that are not on a
  // loaded page; their direct neighbours are drawn around them.
  const searchModelTerms = useCallback(
    async (searchQuery: string, glossaryIdParam?: string) => {
      const signal = modelLoadAbortRef.current?.signal;
      const { data } = await queryClient.fetchQuery(
        ontologyTermSearchQuery({
          q: searchQuery,
          glossary: glossaryIdParam,
          fields: MODEL_TERM_FIELDS.join(','),
          limit: ONTOLOGY_TERMS_PAGE_SIZE,
        })
      );
      stopIfAborted(signal);
      const terms = [...data];
      const matchIds = terms.map((term) => term.id);
      await hydrateNeighbourTerms(terms, signal);
      pendingGlossariesRef.current = [];
      partialGlossaryRef.current = null;
      setHasMoreTerms(false);

      return { terms, matchIds };
    },
    []
  );

  const loadOntologyModel = useCallback(
    async (target: OntologyModelTarget) => {
      const [glossaryResult, metrics] = await Promise.all([
        fetchAllGlossariesPaginated(modelLoadAbortRef.current?.signal),
        fetchVisibleMetrics().catch(() => [] as Metric[]),
      ]);
      const allGlossaries = glossaryResult.glossaries;
      let terms: GlossaryTerm[];
      let searchMatchIds: string[] | null = null;
      if (target.searchQuery) {
        const result = await searchModelTerms(
          target.searchQuery,
          target.glossaryId
        );
        terms = result.terms;
        searchMatchIds = result.matchIds;
      } else if (target.termId) {
        terms = await loadTermNeighbourhood(target.termId);
      } else if (target.glossaryId) {
        terms = await loadNextTermPage(
          allGlossaries.filter((g) => g.id === target.glossaryId)
        );
      } else {
        terms = await loadNextTermPage(allGlossaries);
      }
      const model = buildGraphFromAllTermsCb(terms, allGlossaries);

      return {
        graphData: searchMatchIds
          ? model
          : mergeMetricsIntoGraph(model, metrics, t),
        glossaries: glossaryResult.glossaries,
        isGlossaryListComplete: glossaryResult.complete,
        metrics,
        searchMatchIds,
      } satisfies OntologyModelLoadResult;
    },
    [
      fetchVisibleMetrics,
      loadNextTermPage,
      loadTermNeighbourhood,
      searchModelTerms,
      buildGraphFromAllTermsCb,
      t,
    ]
  );

  const commitOntologyModel = useCallback((result: OntologyModelLoadResult) => {
    setGlossaries(result.glossaries);
    setGlossaryListComplete(result.isGlossaryListComplete);
    metricsRef.current = result.metrics;
    setDataSource('database');
    filterFetchedGlossariesRef.current = new Set();
    setAssetGraphData(null);
    setTermAssetCounts({});
    setFetchError(false);
    setSearchMatchIds(result.searchMatchIds);
    setGraphData(result.graphData);
  }, []);

  const fetchAllGlossaryData = useCallback(
    async (target: OntologyModelTarget = {}) => {
      const generation = ++modelLoadGenerationRef.current;
      loadedSearchQueryRef.current = target.searchQuery ?? '';
      modelLoadAbortRef.current?.abort();
      void cancelOntologyGraphRequests(queryClient);
      modelLoadAbortRef.current = new AbortController();
      setLoading(true);
      try {
        const result = await loadOntologyModel(target);
        if (generation === modelLoadGenerationRef.current) {
          commitOntologyModel(result);
        }
      } catch (error) {
        if (generation === modelLoadGenerationRef.current) {
          showErrorToast(
            isAxiosError(error) ? error : String(error),
            t('server.entity-fetch-error')
          );
          setFetchError(true);
          setGraphData(null);
        }
      } finally {
        if (generation === modelLoadGenerationRef.current) {
          setLoading(false);
        }
      }
    },
    [commitOntologyModel, loadOntologyModel, t]
  );

  const loadAssetsForDataMode = useCallback(async () => {
    const data = graphDataRef.current;
    if (!data) {
      return;
    }

    const gen = dataModeAbortGenRef.current;
    const useSpinner = dataModeInitialLoadUsesSpinnerRef.current;
    if (useSpinner) {
      dataModeInitialLoadUsesSpinnerRef.current = false;
      setLoading(true);
    }

    try {
      const glossaryFilterIds = withoutOntologyAutocompleteAll(
        filters.glossaryIds
      );
      const termNodes = getScopedTermNodes(
        data.nodes,
        glossaryFilterIds,
        scope,
        entityId
      );
      await fetchTermAssetCounts(termNodes, glossaryFilterIds);
      if (dataModeAbortGenRef.current !== gen) {
        return;
      }
      setAssetGraphData(null);
    } finally {
      if (useSpinner && dataModeAbortGenRef.current === gen) {
        setLoading(false);
      }
    }
  }, [filters.glossaryIds, scope, entityId, fetchTermAssetCounts]);

  const mergeGraphResults = useCallback((results: OntologyGraphData[]) => {
    setGraphData((prev) => mergeIncomingGraphResults(prev, results));
  }, []);

  const loadMissingFilteredGlossaries = useCallback(
    async (filtered: string[]) => {
      const loadedGlossaryIds = new Set(
        (graphDataRef.current?.nodes ?? [])
          .map((n) => n.glossaryId)
          .filter((id): id is string => Boolean(id))
      );
      const unloaded = filtered.filter(
        (id) =>
          !loadedGlossaryIds.has(id) &&
          !filterFetchedGlossariesRef.current.has(id)
      );
      if (unloaded.length === 0) {
        return;
      }

      setLoading(true);
      try {
        const results = await Promise.all(
          unloaded.map((id) => fetchGraphDataFromDatabase(id))
        );
        unloaded.forEach((id) => filterFetchedGlossariesRef.current.add(id));
        setGraphData((prev) =>
          mergeMetricsIntoGraph(
            mergeIncomingGraphResults(prev, results),
            metricsRef.current,
            t
          )
        );
      } catch {
        // keep existing graph on error
      } finally {
        setLoading(false);
      }
    },
    [fetchGraphDataFromDatabase, t]
  );

  const modelSearchQuery = filters.searchQuery.trim();
  const modelSearchQueryRef = useRef(modelSearchQuery);
  modelSearchQueryRef.current = modelSearchQuery;

  const scopedModelTarget = useCallback((): OntologyModelTarget | null => {
    const searchQuery = modelSearchQueryRef.current || undefined;
    if (scope === 'global') {
      return { searchQuery };
    }
    if (scope === 'glossary' && glossaryId) {
      return { glossaryId, searchQuery };
    }
    if (scope === 'term' && entityId) {
      return { termId: entityId, glossaryId: termGlossaryId, searchQuery };
    }

    return null;
  }, [scope, glossaryId, entityId, termGlossaryId]);

  // --- Effects ---

  useEffect(() => {
    return () => {
      modelLoadGenerationRef.current += 1;
      modelLoadAbortRef.current?.abort();
      void cancelOntologyGraphRequests(queryClient);
      graphRef.current = null;
      assetFetchControllers.current.forEach((c) => c.abort());
      assetFetchControllers.current.clear();
    };
  }, []);

  useEffect(() => {
    const initializeSettings = async () => {
      const [enabled, relSettings] = await Promise.all([
        checkRdfEnabled(),
        listRelationshipTypes({ limit: 1000 }).catch(() => ({
          data: DEFAULT_GLOSSARY_TERM_RELATION_TYPES_FALLBACK,
        })),
      ]);
      setRdfEnabled(enabled);
      setRelationTypes(relSettings.data);
    };
    initializeSettings();
  }, []);

  useEffect(() => {
    const target = scopedModelTarget();
    if (target) {
      fetchAllGlossaryData(target);
    } else {
      setLoading(false);
    }
  }, [scopedModelTarget, fetchAllGlossaryData]);

  // The search box is debounced by the explorer; Data mode keeps its own
  // query, so switching modes does not reload the model graph.
  useEffect(() => {
    const target = scopedModelTarget();
    if (
      explorationMode === 'model' &&
      target &&
      modelSearchQuery !== loadedSearchQueryRef.current
    ) {
      fetchAllGlossaryData(target);
    }
  }, [
    explorationMode,
    fetchAllGlossaryData,
    modelSearchQuery,
    scopedModelTarget,
  ]);

  useEffect(() => {
    if (explorationMode !== 'data') {
      dataModeAbortGenRef.current++;
      setDataModeNextOffset(0);
      setDataModeTotalTermCount(0);
      if (hasEnteredDataModeRef.current) {
        setLoading(false);
        hasEnteredDataModeRef.current = false;
      }
      setAssetGraphData(null);
      dataModeInitialLoadUsesSpinnerRef.current = false;
      if (isInGlobalDataModeRef.current && savedModelGraphRef.current) {
        setGraphData(savedModelGraphRef.current);
        savedModelGraphRef.current = null;
      }
      isInGlobalDataModeRef.current = false;

      return;
    }

    hasEnteredDataModeRef.current = true;

    if (scope !== 'global') {
      loadAssetsForDataMode();

      return;
    }

    if (!isInGlobalDataModeRef.current) {
      savedModelGraphRef.current = graphDataRef.current;
      isInGlobalDataModeRef.current = true;
    }

    const glossaryFilterIds = withoutOntologyAutocompleteAll(
      filters.glossaryIds
    );
    const gen = ++dataModeAbortGenRef.current;
    setLoading(true);
    setGraphData(null);
    setDataModeNextOffset(0);
    setTermAssetCounts({});
    loadDataModeTerms(glossaryFilterIds)
      .then((result) => {
        if (dataModeAbortGenRef.current !== gen) {
          return;
        }
        setGraphData(result.graphData);
        setDataModeNextOffset(result.nextOffset);
        setDataModeTotalTermCount(result.total);
        setTermAssetCounts(result.termCounts);
        setAssetGraphData(null);
      })
      .catch(() => {})
      .finally(() => {
        if (dataModeAbortGenRef.current === gen) {
          setLoading(false);
        }
      });
  }, [
    explorationMode,
    scope,
    filters.glossaryIds,
    loadAssetsForDataMode,
    loadDataModeTerms,
    dataModeRefreshKey,
  ]);

  useEffect(() => {
    if (explorationMode !== 'model' || scope !== 'global') {
      return;
    }
    const filtered = withoutOntologyAutocompleteAll(filters.glossaryIds);
    if (filtered.length > 0 && !loading) {
      void loadMissingFilteredGlossaries(filtered);
    }
  }, [
    explorationMode,
    scope,
    filters.glossaryIds,
    graphData,
    loading,
    loadMissingFilteredGlossaries,
  ]);

  useEffect(() => {
    onLoadingChange?.(loading);
  }, [loading, onLoadingChange]);

  useEffect(() => {
    if (scope !== 'global' || glossaries.length === 0) {
      return;
    }
    const controller = new AbortController();
    const selectedIds = withoutOntologyAutocompleteAll(filters.glossaryIds);
    const parent = glossaries.find((glossary) =>
      selectedIds.includes(glossary.id)
    )?.fullyQualifiedName;
    setOntologySummary(undefined);
    setIsOntologySummaryUnavailable(false);
    setIsolatedTermDetails([]);
    getOntologySummary(
      { limit: ONTOLOGY_HEALTH_PREVIEW_SIZE, offset: 0, parent },
      controller.signal
    )
      .then((summary) => {
        if (!controller.signal.aborted) {
          setOntologySummary(summary);
        }
      })
      .catch(() => {
        if (!controller.signal.aborted) {
          setOntologySummary(undefined);
          setIsOntologySummaryUnavailable(true);
        }
      });

    return () => controller.abort();
  }, [filters.glossaryIds, glossaries, scope]);

  const isolatedTermIdsToHydrate = useMemo(() => {
    if (!isOntologySummaryUnavailable) {
      return [];
    }
    const health = getOntologyHealthSummary(combinedGraphData, {
      ...DEFAULT_FILTERS,
      glossaryIds: filters.glossaryIds,
    });

    return health.isolatedTerms
      .slice(0, ONTOLOGY_HEALTH_PREVIEW_SIZE)
      .filter(
        (term) =>
          isValidUUID(term.id) && resolveOntologyTermLabel(term) === term.id
      )
      .map((term) => term.id);
  }, [combinedGraphData, filters.glossaryIds, isOntologySummaryUnavailable]);

  useEffect(() => {
    let isCurrentRequest = true;
    if (isolatedTermIdsToHydrate.length === 0) {
      setIsolatedTermDetails([]);

      return () => {
        isCurrentRequest = false;
      };
    }

    getGlossaryTermsByIds(isolatedTermIdsToHydrate)
      .then((terms) => {
        if (isCurrentRequest) {
          setIsolatedTermDetails(terms);
        }
      })
      .catch(() => {
        if (isCurrentRequest) {
          setIsolatedTermDetails([]);
        }
      });

    return () => {
      isCurrentRequest = false;
    };
  }, [isolatedTermIdsToHydrate]);

  const resolvedStatsItems = useMemo(
    () =>
      ontologySummary
        ? [
            `${ontologySummary.totalTerms} ${t('label.term-plural')}`,
            `${ontologySummary.totalRelations} ${t('label.relation-plural')}`,
            `${ontologySummary.isolatedTerms} ${t('label.isolated')}`,
          ]
        : statsItems,
    [statsItems, ontologySummary, t]
  );

  useEffect(() => {
    onStatsChange?.(resolvedStatsItems);
  }, [onStatsChange, resolvedStatsItems]);

  // --- Event handlers ---

  const handleZoomIn = useCallback(() => {
    graphRef.current?.zoomIn();
  }, []);

  const handleZoomOut = useCallback(() => {
    graphRef.current?.zoomOut();
  }, []);

  const handleFitToScreen = useCallback(() => {
    graphRef.current?.fitView();
  }, []);

  const handleExportPng = useCallback(async () => {
    try {
      await graphRef.current?.exportAsPng();
    } catch {
      showErrorToast(t('server.unexpected-error'));
    }
  }, [t]);

  const handleExportSvg = useCallback(async () => {
    try {
      await graphRef.current?.exportAsSvg();
    } catch {
      showErrorToast(t('server.unexpected-error'));
    }
  }, [t]);

  const handleOntologyExportError = useCallback(
    async (error: unknown) => {
      if (isAxiosError(error)) {
        const data = error.response?.data;
        if (data instanceof Blob) {
          try {
            const text = await data.text();
            const parsed = JSON.parse(text);
            showErrorToast(
              parsed?.message ?? parsed?.error ?? t('message.export-failed')
            );

            return;
          } catch {
            // blob wasn't JSON — fall through to generic message
          }
        }
        showErrorToast(
          error.response?.data?.message ?? t('message.export-failed')
        );
      } else {
        showErrorToast(t('message.export-failed'));
      }
    },
    [t]
  );

  const handleExportTurtle = useCallback(async () => {
    if (!exportableGlossaryId || !exportableGlossaryName) {
      return;
    }
    try {
      await downloadGlossaryOntology(
        exportableGlossaryId,
        exportableGlossaryName,
        'turtle'
      );
    } catch (error) {
      await handleOntologyExportError(error);
    }
  }, [exportableGlossaryId, exportableGlossaryName, handleOntologyExportError]);

  const handleExportRdfXml = useCallback(async () => {
    if (!exportableGlossaryId || !exportableGlossaryName) {
      return;
    }
    try {
      await downloadGlossaryOntology(
        exportableGlossaryId,
        exportableGlossaryName,
        'rdfxml'
      );
    } catch (error) {
      await handleOntologyExportError(error);
    }
  }, [exportableGlossaryId, exportableGlossaryName, handleOntologyExportError]);

  const handleExportJsonLd = useCallback(async () => {
    if (!exportableGlossaryId || !exportableGlossaryName) {
      return;
    }
    try {
      await downloadGlossaryOntology(
        exportableGlossaryId,
        exportableGlossaryName,
        'jsonld'
      );
    } catch (error) {
      await handleOntologyExportError(error);
    }
  }, [exportableGlossaryId, exportableGlossaryName, handleOntologyExportError]);

  const handleModeChange = useCallback(
    (mode: ExplorationMode) => {
      if (mode === 'data') {
        modelFiltersRef.current = filters;
        const nextFilters: GraphFilters = {
          ...filters,
          viewMode: 'overview' satisfies GraphViewMode,
          showCrossGlossaryOnly: false,
        };
        if (graphData) {
          dataModeInitialLoadUsesSpinnerRef.current = true;
          setLoading(true);
        }
        setExplorationMode(mode);
        setFilters(nextFilters);
      } else {
        dataFiltersRef.current = filters;
        setSelectedNode(null);
        setExpandedTermIds(new Set());
        setExplorationMode(mode);
        setFilters({
          ...filters,
          viewMode: modelFiltersRef.current.viewMode,
          showCrossGlossaryOnly: modelFiltersRef.current.showCrossGlossaryOnly,
        });
        setTermAssetCounts({});
      }
    },
    [filters, graphData]
  );

  const getNodePath = useCallback((node: OntologyNode) => {
    if (node.entityRef?.type && node.entityRef?.fullyQualifiedName) {
      const nodeType = node.entityRef.type;
      const entityType = Object.values(EntityType).find((v) => v === nodeType);
      if (entityType) {
        return getEntityDetailsPath(
          entityType,
          node.entityRef.fullyQualifiedName
        );
      }
    }
    if (node.type === METRIC_NODE_TYPE && node.fullyQualifiedName) {
      return getEntityDetailsPath(EntityType.METRIC, node.fullyQualifiedName);
    }
    if (node.fullyQualifiedName) {
      return getGlossaryTermDetailsPath(node.fullyQualifiedName);
    }

    return '';
  }, []);

  const handleRefresh = useCallback(() => {
    void invalidateOntologyGraph(queryClient);
    if (explorationMode === 'data') {
      setExpandedTermIds(new Set());
      if (scope === 'global') {
        setDataModeRefreshKey((k) => k + 1);
      } else {
        dataModeInitialLoadUsesSpinnerRef.current = true;
        loadAssetsForDataMode();
      }

      return;
    }
    const target = scopedModelTarget();
    if (target) {
      fetchAllGlossaryData(target);
    }
  }, [
    explorationMode,
    scope,
    scopedModelTarget,
    fetchAllGlossaryData,
    loadAssetsForDataMode,
  ]);

  const performDataModeLoadMore = useCallback(() => {
    if (
      scope !== 'global' ||
      dataModeNextOffset >=
        Math.min(dataModeTotalTermCount, DATA_MODE_MAX_RENDER_COUNT) ||
      isLoadingMoreRef.current
    ) {
      return;
    }

    isLoadingMoreRef.current = true;
    setIsLoadingMore(true);
    const glossaryFilterIds = withoutOntologyAutocompleteAll(
      filters.glossaryIds
    );
    loadDataModeTerms(glossaryFilterIds, dataModeNextOffset)
      .then((result) => {
        mergeGraphResults([result.graphData]);
        setDataModeNextOffset(result.nextOffset);
        setTermAssetCounts((previous) => ({
          ...previous,
          ...result.termCounts,
        }));
        setDataModeTotalTermCount(result.total);
      })
      .catch(() => undefined)
      .finally(() => {
        isLoadingMoreRef.current = false;
        setIsLoadingMore(false);
      });
  }, [
    dataModeNextOffset,
    dataModeTotalTermCount,
    filters.glossaryIds,
    loadDataModeTerms,
    mergeGraphResults,
    scope,
  ]);

  const performLoadMore = useCallback(() => {
    if (explorationMode === 'data') {
      performDataModeLoadMore();

      return;
    }
    const activeGlossaryFilter =
      withoutOntologyAutocompleteAll(filters.glossaryIds).length > 0;

    if (
      activeGlossaryFilter ||
      !hasMoreTerms ||
      isLoadingMoreRef.current ||
      scope === 'term'
    ) {
      return;
    }

    isLoadingMoreRef.current = true;
    setIsLoadingMore(true);
    loadNextTermPage()
      .then((terms) => {
        const newPageData = buildGraphFromAllTerms(
          terms,
          glossaries,
          t,
          new Set(graphDataRef.current?.nodes.map((node) => node.id))
        );
        setGraphData((prev) =>
          mergeMetricsIntoGraph(
            mergeLoadMorePage(prev, newPageData),
            metricsRef.current,
            t
          )
        );
      })
      .catch(() => {})
      .finally(() => {
        isLoadingMoreRef.current = false;
        lastLoadMoreCompletedRef.current = Date.now();
        setIsLoadingMore(false);
      });
  }, [
    explorationMode,
    filters.glossaryIds,
    hasMoreTerms,
    scope,
    loadNextTermPage,
    buildGraphFromAllTermsCb,
    glossaries,
    performDataModeLoadMore,
    t,
  ]);

  // Scrolling fires continuously near an edge; the cooldown stops pages from
  // loading back to back while the user pans there.
  const handleScrollNearEdge = useCallback(() => {
    if (
      Date.now() - lastLoadMoreCompletedRef.current >=
      SCROLL_LOAD_MORE_COOLDOWN_MS
    ) {
      performLoadMore();
    }
  }, [performLoadMore]);

  const handleLoadMore = useCallback(() => {
    performLoadMore();
  }, [performLoadMore]);

  const handleSettingsChange = useCallback((nextSettings: GraphSettings) => {
    setSettings((prev) => (isEqual(prev, nextSettings) ? prev : nextSettings));
  }, []);

  const handleFiltersChange = useCallback((newFilters: GraphFilters) => {
    setFilters((prev) => (isEqual(prev, newFilters) ? prev : newFilters));
  }, []);

  const handleViewModeChange = useCallback((viewMode: GraphViewMode) => {
    setFilters((prev) => ({
      ...prev,
      viewMode,
      showCrossGlossaryOnly: viewMode === 'crossGlossary',
    }));
  }, []);

  const handleGraphNodeClick = useCallback(
    (
      node: OntologyNode,
      _position?: { x: number; y: number },
      meta?: {
        dataModeAssetBadgeClick?: boolean;
        dataModeLoadMoreBadgeClick?: boolean;
      }
    ) => {
      if (explorationMode === 'data' && isTermNode(node)) {
        if (meta?.dataModeLoadMoreBadgeClick) {
          const loaded = node.loadedAssetCount ?? 0;
          void appendTermAssetsForTerm(
            node,
            DATA_MODE_ASSET_LOAD_PAGE_SIZE,
            loaded
          );
          setSelectedNode(null);

          return;
        }
        if (meta?.dataModeAssetBadgeClick) {
          setExpandedTermIds((prev) => {
            const wasExpanded = prev.has(node.id);
            const next = new Set(prev);
            if (wasExpanded) {
              next.delete(node.id);
            } else {
              next.add(node.id);
              const count = termAssetCounts[node.id] ?? node.assetCount ?? 0;
              if (count > 0) {
                void appendTermAssetsForTerm(
                  node,
                  DATA_MODE_ASSET_LOAD_PAGE_SIZE,
                  0
                );
              }
            }

            return next;
          });
          setSelectedNode(null);

          return;
        }
      }
      setSelectedNode(node);
    },
    [explorationMode, appendTermAssetsForTerm, termAssetCounts]
  );

  const handleGraphNodeDoubleClick = useCallback(
    (node: OntologyNode) => {
      const path = getNodePath(node);
      if (!path) {
        return;
      }
      window.open(path, '_blank');
    },
    [getNodePath]
  );

  const handleGraphPaneClick = useCallback(() => {
    setSelectedNode(null);
  }, []);

  const handleNodeDataUpdate = useCallback(
    (nodeId: string, updatedData: EntityData) => {
      void invalidateOntologyGraph(queryClient);
      const applyToNode = (node: OntologyNode): OntologyNode => {
        if (node.id !== nodeId) {
          return node;
        }
        const newLabel =
          updatedData.displayName || updatedData.name || node.label;

        return {
          ...node,
          label: newLabel,
          originalLabel: newLabel,
          ...('description' in updatedData && {
            description: updatedData.description,
          }),
          searchSource: {
            ...node.searchSource,
            ...(updatedData as unknown as Record<string, unknown>),
          },
        };
      };

      setAssetGraphData((prev) =>
        prev ? { ...prev, nodes: prev.nodes.map(applyToNode) } : prev
      );

      setGraphData((prev) =>
        prev ? { ...prev, nodes: prev.nodes.map(applyToNode) } : prev
      );

      setSelectedNode((prev) => (prev ? applyToNode(prev) : prev));
    },
    []
  );

  return {
    graphRef,
    loading,
    fetchError,
    isLoadingMore,
    glossaries,
    relationTypes,
    settings,
    filters,
    explorationMode,
    selectedNode,
    expandedTermIds,
    rdfEnabled,
    graphDataToShow,
    combinedGraphData,
    filteredGraphData,
    hierarchyGraphData,
    hierarchyBakedPositions,
    graphSearchHighlight,
    glossaryColorMap,
    isHierarchyView,
    exportableGlossaryId,
    hasMoreDataTerms,
    ontologySummary,
    isolatedTermDetails,
    // The glossary-filter view loads whole glossaries, so it has no next page.
    hasMoreTerms:
      hasMoreTerms &&
      withoutOntologyAutocompleteAll(filters.glossaryIds).length === 0,
    loadedTermCount,
    totalTermCount,
    setFilters,
    setSelectedNode,
    handleZoomIn,
    handleZoomOut,
    handleFitToScreen,
    handleExportPng,
    handleExportSvg,
    handleExportTurtle,
    handleExportRdfXml,
    handleExportJsonLd,
    handleModeChange,
    handleViewModeChange,
    handleRefresh,
    handleLoadMore,
    /** @deprecated Collate's Studio canvas loads the next page on scroll; use handleLoadMore. */
    handleScrollNearEdge,
    handleSettingsChange,
    handleFiltersChange,
    handleGraphNodeClick,
    handleGraphNodeDoubleClick,
    handleGraphPaneClick,
    handleNodeDataUpdate,
  };
}
