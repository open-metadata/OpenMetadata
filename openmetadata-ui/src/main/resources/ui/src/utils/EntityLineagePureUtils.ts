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

import type { AxiosError } from 'axios';
import { get, isEqual, uniqueId } from 'lodash';
import type { EntityTags } from 'Models';
import type { MouseEvent as ReactMouseEvent } from 'react';
import type { ReactFlowInstance } from 'reactflow';
import type {
  EdgeData,
  LineageConfig,
  LineageConfigFormValues,
} from '../components/Entity/EntityLineage/EntityLineage.interface';
import type {
  LineageEntityReference,
  LineageSourceType,
} from '../components/Lineage/Lineage.interface';
import { LINEAGE_EXPORT_HEADERS } from '../constants/Lineage.constants';
import { EntityLineageNodeType, EntityType } from '../enums/entity.enum';
import type { AddLineage } from '../generated/api/lineage/addLineage';
import { LineageDirection } from '../generated/api/lineage/lineageDirection';
import { PipelineViewMode } from '../generated/configuration/lineageSettings';
import type { Pipeline } from '../generated/entity/data/pipeline';
import type {
  ColumnLineage,
  TempLineageTable,
} from '../generated/type/entityLineage';
import type { EntityReference } from '../generated/type/entityReference';
import { TagSource } from '../generated/type/tagLabel';
import type {
  EdgeDetails,
  EntityLineageResponse,
  LineageData,
  LineageNodeType,
} from '../interface/lineage.interface';
import { addLineage, deleteLineageEdge } from '../rest/miscAPI';
import { invalidateLineageQueries } from '../rest/queries/lineageQuery';
import {
  getNodeLineageData,
  getUpstreamDownstreamNodesEdges,
} from './EntityLineageNodeUtils';
import { getEntityName } from './EntityNameUtils';
import { t } from './i18next/LocalUtil';
import { withUnseenSql } from './Lineage/storedEdge.utils';
import { jsonToCSV } from './StringUtils';
import { showErrorToast } from './ToastUtils';

export const MAX_LINEAGE_LENGTH = 20;

/** Lineage edges minus every removed from -> to pair, filtered in one pass. */
export const withoutLineageEdges = (
  edges: EdgeDetails[],
  removed: { fromId: string; toId: string }[]
): EdgeDetails[] => {
  const removedKeys = new Set(
    removed.map(({ fromId, toId }) => `${fromId}->${toId}`)
  );

  return edges.filter(
    ({ fromEntity, toEntity }) =>
      !removedKeys.has(`${fromEntity.id}->${toEntity.id}`)
  );
};

export const onLoad = (reactFlowInstance: ReactFlowInstance) => {
  reactFlowInstance.fitView();
};

export const onNodeContextMenu = (
  event: ReactMouseEvent,
  _node: import('reactflow').Node
) => {
  event.preventDefault();
};

export const dragHandle = (event: ReactMouseEvent) => {
  event.stopPropagation();
};

export const addLineageHandler = async (edge: AddLineage): Promise<void> => {
  try {
    await addLineage(await withUnseenSql(edge));
    void invalidateLineageQueries();
  } catch (err) {
    showErrorToast(
      err as AxiosError,
      t('server.add-entity-error', {
        entity: t('label.lineage'),
      })
    );

    throw err;
  }
};

export const removeLineageHandler = async (data: EdgeData): Promise<void> => {
  try {
    await deleteLineageEdge(
      data.fromEntity,
      data.fromId,
      data.toEntity,
      data.toId
    );
    void invalidateLineageQueries();
  } catch (err) {
    showErrorToast(
      err as AxiosError,
      t('server.delete-entity-error', {
        entity: t('label.edge-lowercase'),
      })
    );

    throw err;
  }
};

export const getExportEntity = (entity: LineageSourceType) => {
  const {
    name,
    displayName = '',
    fullyQualifiedName = '',
    entityType = '',
    direction = '',
    owners,
    domains,
    tier,
    tags = [],
    depth = '',
  } = entity;

  const classificationTags = [];
  const glossaryTerms = [];

  for (const tag of tags) {
    if (tag.source === TagSource.Classification) {
      classificationTags.push(tag.tagFQN);
    } else if (tag.source === TagSource.Glossary) {
      glossaryTerms.push(tag.tagFQN);
    }
  }

  return {
    name,
    displayName,
    fullyQualifiedName,
    entityType,
    direction,
    owners: owners?.map((owner) => getEntityName(owner) ?? '').join(',') ?? '',
    domains:
      domains?.map((domain) => domain.fullyQualifiedName ?? '').join(',') ?? '',
    tags: classificationTags.join(', '),
    tier: (tier as EntityTags)?.tagFQN ?? '',
    glossaryTerms: glossaryTerms.join(', '),
    depth,
  };
};

export const getExportData = (
  allNodes: LineageSourceType[] | EntityReference[]
) => {
  const exportResultData = allNodes.map((child) =>
    getExportEntity(child as LineageSourceType)
  );

  return jsonToCSV(exportResultData, LINEAGE_EXPORT_HEADERS);
};

export const getColumnFunctionValue = (
  columns: ColumnLineage[],
  sourceFqn: string,
  targetFqn: string
) => {
  const column = columns.find(
    (col) => col.toColumn === targetFqn && col.fromColumns?.includes(sourceFqn)
  );

  return column?.function;
};

export const getLineageEntityExclusionFilter = () => {
  return {
    query: {
      bool: {
        must_not: [
          {
            term: {
              entityType: EntityType.GLOSSARY_TERM,
            },
          },
          {
            term: {
              entityType: EntityType.TAG,
            },
          },
          {
            term: {
              entityType: EntityType.DATA_PRODUCT,
            },
          },
          {
            term: {
              entityType: EntityType.KNOWLEDGE_PAGE,
            },
          },
        ],
      },
    },
  };
};

const createLoadMoreNode = (
  parentNode: LineageNodeType,
  currentCount: number,
  totalCount: number,
  direction: LineageDirection
): LineageNodeType => {
  const uniqueNodeId = uniqueId('node');
  const newNodeId = `loadmore_${uniqueNodeId}`;

  return {
    id: newNodeId,
    columns: [],
    type: EntityLineageNodeType.LOAD_MORE,
    name: `load_more_${uniqueNodeId}_${parentNode.id}`,
    displayName: t('label.load-more-count', {
      count: totalCount - currentCount,
    }),
    fullyQualifiedName: `load_more_${uniqueNodeId}_${parentNode.id}`,
    pagination_data: {
      index: currentCount,
      parentId: parentNode.id,
      childrenLength: totalCount - currentCount,
    },
    entityType: 'load_more',
    direction,
  };
};

const createLoadMoreEdge = (
  parentNode: EntityReference,
  loadMoreNode: EntityReference,
  isDownstream: boolean
): EdgeDetails => {
  const [source, target] = isDownstream
    ? [parentNode, loadMoreNode]
    : [loadMoreNode, parentNode];

  return {
    fromEntity: {
      id: source.id,
      type: source.type,
      fullyQualifiedName: source.fullyQualifiedName ?? '',
    },
    toEntity: {
      id: target.id,
      type: target.type,
      fullyQualifiedName: target.fullyQualifiedName ?? '',
    },
  };
};

const handleNodePagination = (
  node: LineageNodeType,
  currentCount: number,
  isDownstream: boolean
): { newNode?: LineageNodeType; newEdge?: EdgeDetails } => {
  const { paging } = node;
  const totalCount = isDownstream
    ? paging?.entityDownstreamCount
    : paging?.entityUpstreamCount;

  if (!totalCount || totalCount <= 0) {
    return {};
  }

  if (currentCount >= totalCount) {
    return {};
  }

  const loadMoreNode = createLoadMoreNode(
    node,
    currentCount,
    totalCount,
    isDownstream ? LineageDirection.Downstream : LineageDirection.Upstream
  );

  const loadMoreEdge = createLoadMoreEdge(node, loadMoreNode, isDownstream);

  return { newNode: loadMoreNode, newEdge: loadMoreEdge };
};

const processNodeArray = (
  nodes: Record<string, import('../interface/lineage.interface').NodeData>,
  entityFqn: string
): LineageNodeType[] => {
  return Object.values(nodes).map(
    (node) =>
      ({
        ...getNodeLineageData(node.entity),
        paging: {
          entityUpstreamCount: node.paging?.entityUpstreamCount ?? 0,
          entityDownstreamCount: node.paging?.entityDownstreamCount ?? 0,
        },
        nodeDepth: node.nodeDepth,
        upstreamExpandPerformed:
          (node.entity as LineageEntityReference).upstreamExpandPerformed !==
          undefined
            ? (node.entity as LineageEntityReference).upstreamExpandPerformed
            : node.entity.fullyQualifiedName === entityFqn,
        downstreamExpandPerformed:
          (node.entity as LineageEntityReference).downstreamExpandPerformed !==
          undefined
            ? (node.entity as LineageEntityReference).downstreamExpandPerformed
            : node.entity.fullyQualifiedName === entityFqn,
      } as LineageNodeType)
  );
};

/**
 * Drops deep-equal duplicates like `uniqWith(nodes, isEqual)`, but only
 * deep-compares nodes that share an id: equal nodes always do, and comparing
 * every pair is quadratic in the node count.
 */
const removeDuplicateNodes = (nodes: LineageNodeType[]) => {
  const keptById = new Map<string, LineageNodeType[]>();

  return nodes.filter((node) => {
    const kept = keptById.get(node.id) ?? [];
    if (kept.some((other) => isEqual(other, node))) {
      return false;
    }
    kept.push(node);
    keptById.set(node.id, kept);

    return true;
  });
};

const processPipelineEdge = (
  edge: EdgeDetails,
  pipelineNode: Pipeline
): EdgeDetails[] => {
  const pipelineEntityType = String(get(pipelineNode, 'entityType'));
  const pipelineRef = {
    id: pipelineNode.id,
    type: pipelineEntityType,
    fullyQualifiedName: pipelineNode.fullyQualifiedName ?? '',
  };

  return [
    { fromEntity: edge.fromEntity, toEntity: pipelineRef, extraInfo: edge },
    { fromEntity: pipelineRef, toEntity: edge.toEntity, extraInfo: edge },
  ];
};

// A lineage response can carry tens of thousands of edges, so every pass
// below stays linear: a quadratic one froze the tab for minutes (#34904).
const processEdges = (
  edges: EdgeDetails[],
  nodesArray: LineageNodeType[]
): EdgeDetails[] => {
  const nodesByFqn = new Map<string | undefined, LineageNodeType>();
  nodesArray.forEach((node) => {
    if (!nodesByFqn.has(node.fullyQualifiedName)) {
      nodesByFqn.set(node.fullyQualifiedName, node);
    }
  });

  const processedEdges: EdgeDetails[] = [];
  edges.forEach((edge) => {
    const pipelineNode = edge.pipeline
      ? nodesByFqn.get(edge.pipeline.fullyQualifiedName)
      : undefined;

    if (pipelineNode) {
      processedEdges.push(
        ...processPipelineEdge(edge, pipelineNode as unknown as Pipeline)
      );
    } else {
      processedEdges.push(edge);
    }
  });

  return processedEdges;
};

const countEdgesByEndpoint = (
  edges: Record<string, EdgeDetails>,
  endpoint: 'fromEntity' | 'toEntity'
) => {
  const counts = new Map<string, number>();
  Object.values(edges).forEach((edge) => {
    if (edge.revealed) {
      return;
    }
    const id = edge[endpoint].id;
    counts.set(id, (counts.get(id) ?? 0) + 1);
  });

  return counts;
};

const processPagination = (
  nodesArray: LineageNodeType[],
  downstreamEdges: Record<string, EdgeDetails>,
  upstreamEdges: Record<string, EdgeDetails>
): {
  newNodes: LineageNodeType[];
  newEdges: EdgeDetails[];
} => {
  const newNodes: LineageNodeType[] = [];
  const newEdges: EdgeDetails[] = [];
  const downstreamCounts = countEdgesByEndpoint(downstreamEdges, 'fromEntity');
  const upstreamCounts = countEdgesByEndpoint(upstreamEdges, 'toEntity');

  const eligibleNodes = nodesArray.filter(
    (node) =>
      ![EntityType.PIPELINE, EntityType.STORED_PROCEDURE].includes(
        get(node, 'entityType') as EntityType
      )
  );

  eligibleNodes.forEach((node) => {
    const downstream = handleNodePagination(
      node,
      downstreamCounts.get(node.id) ?? 0,
      true
    );
    if (downstream.newNode && downstream.newEdge) {
      newNodes.push(downstream.newNode);
      newEdges.push(downstream.newEdge);
    }

    const upstream = handleNodePagination(
      node,
      upstreamCounts.get(node.id) ?? 0,
      false
    );
    if (upstream.newNode && upstream.newEdge) {
      newNodes.push(upstream.newNode);
      newEdges.push(upstream.newEdge);
    }
  });

  return { newNodes, newEdges };
};

const getOrCreateTempNode = (
  nameOrFqn: string,
  existingByFqn: Map<string, LineageNodeType>,
  newTempNodes: Map<string, LineageNodeType>
): LineageNodeType => {
  const existing = existingByFqn.get(nameOrFqn);
  if (existing) {
    return existing;
  }
  if (newTempNodes.has(nameOrFqn)) {
    return newTempNodes.get(nameOrFqn) as LineageNodeType;
  }
  const tempNode: LineageNodeType = {
    id: `temp_${nameOrFqn}`,
    name: nameOrFqn,
    displayName: nameOrFqn,
    fullyQualifiedName: nameOrFqn,
    type: EntityType.TABLE,
    entityType: EntityType.TABLE,
    isTempTable: true,
    columns: [],
  };
  newTempNodes.set(nameOrFqn, tempNode);

  return tempNode;
};

/** Links a temp hop to the stored edge it was expanded from. */
const getEdgeEndpointsKey = (edge: EdgeDetails) =>
  `${edge.fromEntity.id}-${edge.toEntity.id}`;

const extractTempLineageNodes = (
  edges: EdgeDetails[],
  existingNodes: LineageNodeType[]
): { nodes: LineageNodeType[]; edges: EdgeDetails[] } => {
  const newTempNodes = new Map<string, LineageNodeType>();
  const newEdges: EdgeDetails[] = [];

  const existingByFqn = new Map(
    existingNodes
      .filter((n): n is LineageNodeType & { fullyQualifiedName: string } =>
        Boolean(n.fullyQualifiedName)
      )
      .map((n) => [n.fullyQualifiedName, n])
  );

  edges.forEach((edge) => {
    if (!edge.tempLineageTables?.length) {
      return;
    }
    const tempHopOf = getEdgeEndpointsKey(edge);
    edge.tempLineageTables.forEach((hop: TempLineageTable) => {
      const fromNode = getOrCreateTempNode(
        hop.fromEntity,
        existingByFqn,
        newTempNodes
      );
      const toNode = getOrCreateTempNode(
        hop.toEntity,
        existingByFqn,
        newTempNodes
      );
      newEdges.push({
        tempHopOf,
        fromEntity: {
          id: fromNode.id,
          type: fromNode.type ?? EntityType.TABLE,
          fullyQualifiedName: fromNode.fullyQualifiedName,
        },
        toEntity: {
          id: toNode.id,
          type: toNode.type ?? EntityType.TABLE,
          fullyQualifiedName: toNode.fullyQualifiedName,
        },
      });
    });
  });

  const pureNewNodes = Array.from(newTempNodes.values()).filter(
    (n) => !existingByFqn.has(n.fullyQualifiedName ?? '')
  );

  return { nodes: pureNewNodes, edges: newEdges };
};

/**
 * The cross edges whose two ends are both loaded. One end of a cross edge can
 * sit on a page not loaded yet; it is drawn once that page is.
 */
const getDrawnCrossEdges = (
  crossEdges: Record<string, EdgeDetails> | undefined,
  nodesArray: LineageNodeType[]
): EdgeDetails[] => {
  const loaded = new Set(nodesArray.map((node) => node.fullyQualifiedName));

  return Object.values(crossEdges ?? {}).filter(
    (edge) =>
      loaded.has(edge.fromEntity.fullyQualifiedName) &&
      loaded.has(edge.toEntity.fullyQualifiedName)
  );
};

/**
 * The edge with its own SQL. The server sends SQL on the target node, for the
 * edges that share it. An edit saves the edge whole, so without its SQL the
 * edit would delete it.
 */
const withOwnSql = (
  edge: EdgeDetails,
  nodeById: Map<string, LineageNodeType>
): EdgeDetails => {
  if (edge.sqlQuery || !edge.sqlQueryKey) {
    return edge;
  }
  const queries = nodeById.get(edge.toEntity.id)?.lineageSqlQueries;

  return { ...edge, sqlQuery: queries?.[edge.sqlQueryKey] };
};

export const parseLineageData = (
  data: LineageData,
  entityFqn: string,
  rootFqn: string,
  pipelineViewMode: PipelineViewMode = PipelineViewMode.Node
): {
  nodes: LineageNodeType[];
  edges: EdgeDetails[];
  entity: LineageNodeType;
} => {
  const { nodes, downstreamEdges, upstreamEdges, crossEdges } = data;

  const nodesArray = removeDuplicateNodes(processNodeArray(nodes, rootFqn));

  const processedNodes: LineageNodeType[] = [...nodesArray];

  const nodeById = new Map(nodesArray.map((node) => [node.id, node]));

  // Cross edges are drawn but left out of the pagination below, which counts
  // a node's drawn children to know where its next page starts.
  const allEdges = [
    ...Object.values(downstreamEdges),
    ...Object.values(upstreamEdges),
    ...getDrawnCrossEdges(crossEdges, nodesArray),
  ].map((edge) => withOwnSql(edge, nodeById));
  const processedEdges =
    pipelineViewMode === PipelineViewMode.Node
      ? processEdges(allEdges, nodesArray)
      : allEdges;

  const { newNodes, newEdges } = processPagination(
    nodesArray,
    downstreamEdges,
    upstreamEdges
  );

  const finalNodes = [...processedNodes, ...newNodes];
  const finalEdges = [
    ...(processedEdges as unknown as EdgeDetails[]),
    ...newEdges,
  ];

  const { nodes: tempNodes, edges: tempEdges } = extractTempLineageNodes(
    finalEdges,
    finalNodes
  );

  const entity = nodesArray.find(
    (node) => node.fullyQualifiedName === entityFqn
  ) as LineageNodeType;

  // The edges that were expanded stay alongside their hops, so the temp tables
  // can be hidden without refetching; applyTempTableVisibility picks one view.
  return {
    nodes: [...finalNodes, ...tempNodes],
    edges: [...finalEdges, ...tempEdges],
    entity,
  };
};

/**
 * The lineage to draw: temp tables between two tables when `show`, otherwise
 * the direct edge between them. Returns the input unchanged when it has no
 * temp hops.
 */
export const applyTempTableVisibility = <T extends EntityLineageResponse>(
  lineage: T,
  show: boolean
): T => {
  const edges = lineage.edges ?? [];
  if (!edges.some((edge) => edge.tempHopOf)) {
    return lineage;
  }

  // Stored edges that share a temp table each keep their own copy of the
  // shared hop (pruneTempLineage needs them), but only one is drawn.
  const drawnHops = new Set<string>();

  return show
    ? {
        ...lineage,
        edges: edges.filter((edge) => {
          if (edge.tempLineageTables?.length) {
            return false;
          }
          if (!edge.tempHopOf) {
            return true;
          }
          const hop = getEdgeEndpointsKey(edge);
          if (drawnHops.has(hop)) {
            return false;
          }
          drawnHops.add(hop);

          return true;
        }),
      }
    : {
        ...lineage,
        nodes: (lineage.nodes ?? []).filter((node) => !node.isTempTable),
        edges: edges.filter((edge) => !edge.tempHopOf),
      };
};

/**
 * Keeps a stored edge and its temp hops consistent after an edit made in one
 * view: drops an edge with temp tables whose end node is gone, the hops of a
 * stored edge that is gone, and temp tables no edge reaches. Returns the input
 * unchanged when nothing needs dropping.
 */
export const pruneTempLineage = (
  lineage: EntityLineageResponse
): EntityLineageResponse => {
  const edges = lineage.edges ?? [];
  const nodes = lineage.nodes ?? [];
  if (!edges.some((edge) => edge.tempHopOf || edge.tempLineageTables?.length)) {
    return lineage;
  }

  const nodeIds = new Set(nodes.map((node) => node.id));
  if (lineage.entity?.id) {
    nodeIds.add(lineage.entity.id);
  }
  const keptStored = edges.filter(
    (edge) =>
      !edge.tempLineageTables?.length ||
      (nodeIds.has(edge.fromEntity.id) && nodeIds.has(edge.toEntity.id))
  );
  const storedKeys = new Set(
    keptStored
      .filter((edge) => edge.tempLineageTables?.length)
      .map(getEdgeEndpointsKey)
  );
  const keptEdges = keptStored.filter(
    (edge) => !edge.tempHopOf || storedKeys.has(edge.tempHopOf)
  );
  const reachedIds = new Set(
    keptEdges.flatMap((edge) => [edge.fromEntity.id, edge.toEntity.id])
  );
  const keptNodes = nodes.filter(
    (node) => !node.isTempTable || reachedIds.has(node.id)
  );

  return keptEdges.length === edges.length && keptNodes.length === nodes.length
    ? lineage
    : { ...lineage, nodes: keptNodes, edges: keptEdges };
};

export const getLineageConfigFormValues = (
  config: LineageConfig
): Omit<LineageConfigFormValues, 'showTempTables'> => ({
  upstreamDepth: String(config.upstreamDepth ?? ''),
  downstreamDepth: String(config.downstreamDepth ?? ''),
  nodesPerLayer: String(config.nodesPerLayer ?? ''),
});

/**
 * Drops the nodes no remaining edge reaches from the entity. Temp hops whose
 * stored edge is gone are pruned first: left behind, they would keep the far
 * end of a removed edge reachable.
 */
export const dropUnreachableNodes = (
  lineage: EntityLineageResponse,
  entityFqn: string
): EntityLineageResponse => {
  const pruned = pruneTempLineage(lineage);
  const { downstreamEdges, upstreamEdges } = getUpstreamDownstreamNodesEdges(
    pruned.edges ?? [],
    pruned.nodes ?? [],
    entityFqn
  );

  return {
    ...pruned,
    nodes: (pruned.nodes ?? []).filter(
      (node) =>
        downstreamEdges?.some((edge) => edge.toEntity.id === node.id) ||
        upstreamEdges?.some((edge) => edge.fromEntity.id === node.id)
    ),
  };
};
