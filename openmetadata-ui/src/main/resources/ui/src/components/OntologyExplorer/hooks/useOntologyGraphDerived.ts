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

import { useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { Glossary } from '../../../generated/entity/data/glossary';
import { RelationshipType } from '../../../generated/entity/data/relationshipType';
import {
  LayoutEngine,
  RELATION_COLORS,
  toLayoutEngineType,
  withoutOntologyAutocompleteAll,
} from '../OntologyExplorer.constants';
import {
  ExplorationMode,
  GraphFilters,
  GraphSettings,
  OntologyEdge,
  OntologyExplorerProps,
  OntologyGraphData,
  OntologyNode,
} from '../OntologyExplorer.interface';
import {
  ASSET_NODE_TYPE,
  ASSET_RELATION_TYPE,
  GLOSSARY_COLORS,
  METRIC_NODE_TYPE,
  projectOntologyRelationsToAssets,
  SEMANTIC_PROJECTION_EDGE_KIND,
} from '../utils/graphBuilders';
import {
  computeGraphSearchHighlight,
  highlightMatchedNodes,
} from '../utils/graphSearchHighlight';
import { buildHierarchyGraphs } from '../utils/hierarchyGraphBuilder';
import { computeGlossaryGroupPositions } from '../utils/layoutCalculations';

export interface UseOntologyGraphDerivedOptions {
  graphData: OntologyGraphData | null;
  assetGraphData: OntologyGraphData | null;
  loadingTermIds: Set<string>;
  termAssetCounts: Record<string, number>;
  filters: GraphFilters;
  explorationMode: ExplorationMode;
  glossaries: Glossary[];
  relationTypes: RelationshipType[];
  settings: GraphSettings;
  scope: OntologyExplorerProps['scope'];
  entityId?: string;
  glossaryId?: string;
  termGlossaryId?: string;
  dataSource: 'rdf' | 'database';
  /** Term ids the server matched for the model-mode search, or null when not searching. */
  searchMatchIds?: string[] | null;
}

export function useOntologyGraphDerived({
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
  searchMatchIds = null,
}: UseOntologyGraphDerivedOptions) {
  const { t } = useTranslation();

  const glossaryColorMap = useMemo(() => {
    const map: Record<string, string> = {};
    glossaries.forEach((g, i) => {
      map[g.id] = GLOSSARY_COLORS[i % GLOSSARY_COLORS.length];
    });

    return map;
  }, [glossaries]);

  const loadedAssetCountPerTerm = useMemo(() => {
    const assetsByTerm = new Map<string, Set<string>>();
    const nodeTypeById = new Map(
      [...(graphData?.nodes ?? []), ...(assetGraphData?.nodes ?? [])].map(
        (node) => [node.id, node.type]
      )
    );
    [...(graphData?.edges ?? []), ...(assetGraphData?.edges ?? [])].forEach(
      (e) => {
        if (e.relationType === ASSET_RELATION_TYPE) {
          const fromType = nodeTypeById.get(e.from);
          const termId = fromType === ASSET_NODE_TYPE ? e.to : e.from;
          const assetId = fromType === ASSET_NODE_TYPE ? e.from : e.to;
          const assets = assetsByTerm.get(termId) ?? new Set<string>();
          assets.add(assetId);
          assetsByTerm.set(termId, assets);
        }
      }
    );

    return Object.fromEntries(
      [...assetsByTerm].map(([termId, assetIds]) => [termId, assetIds.size])
    );
  }, [assetGraphData, graphData]);

  const combinedGraphData = useMemo(() => {
    if (!graphData) {
      return null;
    }

    if (explorationMode === 'data') {
      const nodesWithAssetCounts = graphData.nodes.map((node) => {
        if (
          node.type !== 'glossaryTerm' &&
          node.type !== 'glossaryTermIsolated'
        ) {
          return node;
        }

        return {
          ...node,
          assetCount: termAssetCounts[node.id] ?? 0,
          loadedAssetCount: loadedAssetCountPerTerm[node.id] ?? 0,
          isLoadingAssets: loadingTermIds.has(node.id),
        };
      });

      if (!assetGraphData) {
        return projectOntologyRelationsToAssets({
          nodes: nodesWithAssetCounts,
          edges: graphData.edges,
        });
      }

      const mergedNodeIds = new Set(nodesWithAssetCounts.map((n) => n.id));
      const mergedNodes = [...nodesWithAssetCounts];
      assetGraphData.nodes.forEach((n) => {
        if (!mergedNodeIds.has(n.id)) {
          mergedNodeIds.add(n.id);
          mergedNodes.push(n);
        }
      });

      const edgeKey = (e: OntologyEdge) =>
        `${e.from}-${e.to}-${e.relationType}-${e.edgeKind ?? ''}`;
      const mergedEdgeKeys = new Set(graphData.edges.map(edgeKey));
      const mergedEdges = [...graphData.edges];
      assetGraphData.edges.forEach((e) => {
        const k = edgeKey(e);
        if (!mergedEdgeKeys.has(k)) {
          mergedEdgeKeys.add(k);
          mergedEdges.push(e);
        }
      });

      return projectOntologyRelationsToAssets({
        nodes: mergedNodes,
        edges: mergedEdges,
      });
    }

    return graphData;
  }, [
    graphData,
    assetGraphData,
    explorationMode,
    termAssetCounts,
    loadedAssetCountPerTerm,
    loadingTermIds,
  ]);

  const filteredGraphData = useMemo(() => {
    if (!combinedGraphData) {
      return null;
    }

    let filteredNodes = [...combinedGraphData.nodes];
    let filteredEdges = [...combinedGraphData.edges];

    const glossaryFilterIds = withoutOntologyAutocompleteAll(
      filters.glossaryIds
    );
    const relationTypeFilterIds = withoutOntologyAutocompleteAll(
      filters.relationTypes
    );

    if (glossaryFilterIds.length > 0) {
      const glossaryTermIds = new Set(
        filteredNodes
          .filter(
            (n) =>
              n.type !== METRIC_NODE_TYPE &&
              n.type !== ASSET_NODE_TYPE &&
              n.glossaryId &&
              glossaryFilterIds.includes(n.glossaryId)
          )
          .map((n) => n.id)
      );

      const edgeKey = (e: OntologyEdge) =>
        `${e.from}-${e.to}-${e.relationType}-${e.edgeKind ?? ''}`;
      const glossaryNeighborIds = new Set<string>(glossaryTermIds);
      const glossaryEdgeKeys = new Set<string>();

      filteredEdges.forEach((edge) => {
        const isIncidentToGlossary =
          glossaryTermIds.has(edge.from) || glossaryTermIds.has(edge.to);
        if (!isIncidentToGlossary) {
          return;
        }
        glossaryNeighborIds.add(edge.from);
        glossaryNeighborIds.add(edge.to);
        glossaryEdgeKeys.add(edgeKey(edge));
      });
      filteredEdges.forEach((edge) => {
        if (
          edge.edgeKind === SEMANTIC_PROJECTION_EDGE_KIND &&
          glossaryNeighborIds.has(edge.from) &&
          glossaryNeighborIds.has(edge.to)
        ) {
          glossaryEdgeKeys.add(edgeKey(edge));
        }
      });

      filteredNodes = filteredNodes.filter((n) => {
        if (n.type === 'glossary') {
          return glossaryFilterIds.includes(n.id);
        }

        return glossaryNeighborIds.has(n.id);
      });
      filteredEdges = filteredEdges.filter((e) =>
        glossaryEdgeKeys.has(edgeKey(e))
      );
    }

    if (relationTypeFilterIds.length > 0) {
      const nodeTypeMap = new Map(filteredNodes.map((n) => [n.id, n.type]));

      // Snapshot which nodes have any edge before relation-type filtering.
      // This distinguishes truly isolated nodes (never had an edge) from nodes
      // that are connected but whose edge type doesn't match the active filter.
      const nodesWithAnyEdge = new Set<string>();
      filteredEdges.forEach((e) => {
        nodesWithAnyEdge.add(e.from);
        nodesWithAnyEdge.add(e.to);
      });

      filteredEdges = filteredEdges.filter((e) => {
        const fromType = nodeTypeMap.get(e.from);
        const toType = nodeTypeMap.get(e.to);
        const involvesAssetOrMetric =
          fromType === ASSET_NODE_TYPE ||
          fromType === METRIC_NODE_TYPE ||
          toType === ASSET_NODE_TYPE ||
          toType === METRIC_NODE_TYPE;
        if (explorationMode === 'data' && involvesAssetOrMetric) {
          return e.edgeKind === SEMANTIC_PROJECTION_EDGE_KIND
            ? relationTypeFilterIds.includes(e.relationType)
            : true;
        }

        return relationTypeFilterIds.includes(e.relationType);
      });

      const connectedByRelationType = new Set<string>();
      filteredEdges.forEach((e) => {
        connectedByRelationType.add(e.from);
        connectedByRelationType.add(e.to);
      });
      // Keep a node when:
      //   - it has a matching-type edge, OR
      //   - showIsolatedNodes is on AND it had no edges at all before this filter
      //     (a truly isolated term, not a term whose edges were just filtered away)
      // Glossary root nodes are never kept here — they are structural labels with
      // no edges; the glossary filter block already controls their visibility.
      filteredNodes = filteredNodes.filter(
        (n) =>
          connectedByRelationType.has(n.id) ||
          (filters.showIsolatedNodes &&
            n.type !== 'glossary' &&
            !nodesWithAnyEdge.has(n.id))
      );
    }

    if (filters.showCrossGlossaryOnly) {
      const nodeById = new Map(filteredNodes.map((node) => [node.id, node]));
      filteredEdges = filteredEdges.filter((edge) => {
        const fromGlossary = nodeById.get(edge.from)?.glossaryId;
        const toGlossary = nodeById.get(edge.to)?.glossaryId;

        return fromGlossary && toGlossary && fromGlossary !== toGlossary;
      });

      const nodeIds = new Set<string>();
      filteredEdges.forEach((edge) => {
        nodeIds.add(edge.from);
        nodeIds.add(edge.to);
      });
      filteredNodes = filteredNodes.filter((node) => nodeIds.has(node.id));
    }

    if (!filters.showIsolatedNodes) {
      const connectedIds = new Set<string>();
      filteredEdges.forEach((e) => {
        connectedIds.add(e.from);
        connectedIds.add(e.to);
      });
      filteredNodes = filteredNodes.filter(
        (n) => connectedIds.has(n.id) || n.type === 'glossary'
      );
    }

    if (scope === 'term' && entityId) {
      const termEdges = filteredEdges.filter(
        (e) => e.from === entityId || e.to === entityId
      );
      const visibleNodeIds = new Set<string>([entityId]);
      termEdges.forEach((e) => {
        visibleNodeIds.add(e.from);
        visibleNodeIds.add(e.to);
      });
      filteredNodes = filteredNodes.filter((n) => visibleNodeIds.has(n.id));
      filteredEdges = termEdges;
    }

    return { nodes: filteredNodes, edges: filteredEdges };
  }, [combinedGraphData, filters, explorationMode, scope, entityId]);

  const isHierarchyView = useMemo(
    () => filters.viewMode === 'hierarchy',
    [filters.viewMode]
  );

  const hierarchyGraphData = useMemo(() => {
    if (!isHierarchyView || !filteredGraphData) {
      return null;
    }

    const terms = filteredGraphData.nodes.filter(
      (n) => n.type !== ASSET_NODE_TYPE && n.type !== METRIC_NODE_TYPE
    );
    const termIds = new Set(terms.map((term) => term.id));
    const relations = filteredGraphData.edges.filter(
      (e) => termIds.has(e.from) && termIds.has(e.to)
    );
    const glossaryNames: Record<string, string> = {};
    glossaries.forEach((g) => {
      if (g.id && g.name) {
        glossaryNames[g.id] = g.name;
      }
    });

    return buildHierarchyGraphs({
      terms,
      relations,
      relationTypes,
      relationColors: RELATION_COLORS,
      glossaryNames,
    });
  }, [isHierarchyView, filteredGraphData, relationTypes, glossaries]);

  const hierarchyBakedPositions = useMemo(() => {
    if (!isHierarchyView || !hierarchyGraphData) {
      return undefined;
    }
    const engine = toLayoutEngineType(settings.layout);
    if (engine !== LayoutEngine.Circular) {
      return undefined;
    }

    return computeGlossaryGroupPositions(hierarchyGraphData.nodes, engine);
  }, [hierarchyGraphData, isHierarchyView, settings.layout]);

  const graphSearchHighlight = useMemo(() => {
    const baseData =
      isHierarchyView && hierarchyGraphData
        ? hierarchyGraphData
        : filteredGraphData;

    if (!baseData) {
      return null;
    }
    // Model mode searches on the server; only Data mode matches loaded text.
    if (explorationMode === 'model') {
      return searchMatchIds
        ? highlightMatchedNodes(baseData.edges, searchMatchIds)
        : null;
    }

    return computeGraphSearchHighlight(
      baseData.nodes,
      baseData.edges,
      filters.searchQuery,
      glossaries,
      relationTypes
    );
  }, [
    filteredGraphData,
    hierarchyGraphData,
    isHierarchyView,
    filters.searchQuery,
    glossaries,
    relationTypes,
    explorationMode,
    searchMatchIds,
  ]);

  const graphDataToShow = useMemo(() => {
    let data: OntologyGraphData | null;

    if (isHierarchyView && hierarchyGraphData) {
      data = {
        nodes: hierarchyGraphData.nodes,
        edges: hierarchyGraphData.edges.map((e) => ({
          from: e.from,
          to: e.to,
          relationType: e.relationType,
          ...(e.inverseRelationType
            ? { inverseRelationType: e.inverseRelationType }
            : {}),
          label: e.relationType,
        })),
      };
    } else {
      data = filteredGraphData;
    }

    return data;
  }, [isHierarchyView, hierarchyGraphData, filteredGraphData]);

  const selectedGlossaryIds = withoutOntologyAutocompleteAll(
    filters.glossaryIds
  );
  let exportableGlossaryId: string | undefined;
  if (scope === 'glossary') {
    exportableGlossaryId = glossaryId;
  } else if (scope === 'term') {
    exportableGlossaryId = termGlossaryId;
  } else if (selectedGlossaryIds.length === 1) {
    exportableGlossaryId = selectedGlossaryIds[0];
  } else {
    exportableGlossaryId = undefined;
  }

  const exportableGlossaryName = exportableGlossaryId
    ? glossaries.find((g) => g.id === exportableGlossaryId)?.name ??
      exportableGlossaryId
    : undefined;

  const statsItems = useMemo(() => {
    if (!graphDataToShow) {
      return [];
    }
    const termCount = graphDataToShow.nodes.filter(
      (n) => n.type === 'glossaryTerm' || n.type === 'glossaryTermIsolated'
    ).length;
    const metricCount = graphDataToShow.nodes.filter(
      (n) => n.type === METRIC_NODE_TYPE
    ).length;
    const assetCount =
      explorationMode === 'data'
        ? graphDataToShow.nodes
            .filter(
              (n) =>
                n.type === 'glossaryTerm' || n.type === 'glossaryTermIsolated'
            )
            .reduce((sum, n) => sum + ((n as OntologyNode).assetCount ?? 0), 0)
        : graphDataToShow.nodes.filter((n) => n.type === ASSET_NODE_TYPE)
            .length;
    const relationCount = graphDataToShow.edges.length;
    const isolatedCount = graphDataToShow.nodes.filter(
      (n) => n.type === 'glossaryTermIsolated'
    ).length;
    const sourceLabel = dataSource === 'rdf' ? ' (RDF)' : '';

    return [
      `${termCount} ${t('label.term-plural')}`,
      ...(metricCount > 0
        ? [`${metricCount} ${t('label.metric-plural')}`]
        : []),
      ...(explorationMode === 'data' && assetCount > 0
        ? [`${assetCount} ${t('label.data-asset-plural')}`]
        : []),
      `${relationCount} ${t('label.relation-plural')}`,
      `${isolatedCount} ${t('label.isolated')}${sourceLabel}`,
    ];
  }, [graphDataToShow, dataSource, explorationMode, t]);

  return {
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
  };
}
