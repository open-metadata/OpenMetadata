/*
 *  Copyright 2026 Collate.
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
import { isEmpty, uniqBy } from 'lodash';
import { Connection, Edge, Node, ReactFlowInstance } from 'reactflow';
import { ZOOM_TRANSITION_DURATION } from '../../../constants/Lineage.constants';
import { EntityType } from '../../../enums/entity.enum';
import { LineageDirection } from '../../../generated/api/lineage/lineageDirection';
import { LineageSceneNode } from '../../../generated/api/lineage/lineageScene';
import { Table } from '../../../generated/entity/data/table';
import {
  ColumnLineage,
  LineageDetails,
} from '../../../generated/type/entityLineage';
import {
  LineagePlatformView,
  LineageTimeRange,
} from '../../../hooks/lineage/types';
import {
  EdgeDetails,
  EntityLineageResponse,
  LineageNodeType,
  NodeData,
} from '../../../interface/lineage.interface';
import {
  createEdgesAndEdgeMaps,
  getUpdatedColumnsFromEdge,
} from '../../../utils/EntityLineageEdgeUtils';
import { centerNodePosition } from '../../../utils/EntityLineageLayoutUtils';
import { createNodes } from '../../../utils/EntityLineageNodeUtils';
import { getEntityReferenceFromEntity } from '../../../utils/EntityReferenceUtils';
import { LineageConfig } from '../../Entity/EntityLineage/EntityLineage.interface';
import { SourceType } from '../../SearchedData/SearchedData.interface';
import { getRealEntityRef } from '../LineageMap/LineageMapEdit.utils';

type GraphNode = { id: string };
type GraphEdge = { source: string; target: string };

const appendAdjacency = (
  map: Map<string, string[]>,
  key: string,
  neighbor: string
): void => {
  const list = map.get(key);
  if (list) {
    list.push(neighbor);
  } else {
    map.set(key, [neighbor]);
  }
};

const collectReachableNodeIds = (
  startId: string,
  adjacency: Map<string, string[]>,
  visited: Set<string>
): void => {
  const queue = [startId];
  let index = 0;

  while (index < queue.length) {
    const neighbors = adjacency.get(queue[index++]);
    for (const neighborId of neighbors ?? []) {
      if (!visited.has(neighborId)) {
        visited.add(neighborId);
        queue.push(neighborId);
      }
    }
  }
};

/**
 * Ids of every drawn node upstream or downstream of `selectedId`, itself
 * included, in O(N + E). Edges touching a node that is not drawn are ignored.
 */
export const getTracedNodeIds = (
  selectedId: string,
  nodes: GraphNode[],
  edges: GraphEdge[]
): Set<string> => {
  const nodeIds = new Set(nodes.map((node) => node.id));
  const incomingByTarget = new Map<string, string[]>();
  const outgoingBySource = new Map<string, string[]>();

  for (const edge of edges) {
    if (nodeIds.has(edge.source) && nodeIds.has(edge.target)) {
      appendAdjacency(incomingByTarget, edge.target, edge.source);
      appendAdjacency(outgoingBySource, edge.source, edge.target);
    }
  }

  // Each direction keeps its own visited set: in a cycle the upstream walk
  // reaches downstream nodes too, and a shared set would stop the downstream
  // walk from expanding them.
  const upstream = new Set<string>([selectedId]);
  const downstream = new Set<string>([selectedId]);
  collectReachableNodeIds(selectedId, incomingByTarget, upstream);
  collectReachableNodeIds(selectedId, outgoingBySource, downstream);

  return new Set([...upstream, ...downstream]);
};

// `toLineageNode` overwrites the entity's own id with the scene node id so
// React Flow can key on it, which leaves `data.node.id` looking like
// `container:<uuid>` rather than the entity's UUID. The drawer this feeds is
// generic and fetches permissions by id, so that scene id reaches
// /api/v1/permissions/<type>/<type>:<uuid>, 404s, and the panel tells the user
// they lack View Data Asset on an entity they can read -- an admin included.
// `handleEntityUpdate` reads the same id as its entity fallback. Hand both the
// real id whenever the scene carries one, and leave legacy nodes, which have no
// sceneNode, exactly as they were.
export const toDrawerEntity = (node: Node): SourceType => {
  const details = node.data?.node as SourceType;
  const sceneNode = (node.data as { sceneNode?: LineageSceneNode } | undefined)
    ?.sceneNode;
  const entityId = getRealEntityRef(sceneNode)?.id;

  return entityId ? ({ ...details, id: entityId } as SourceType) : details;
};

export const parseEpochParam = (value: string | null): number | undefined => {
  if (!value) {
    return undefined;
  }
  const parsed = Number(value);

  return Number.isFinite(parsed) ? parsed : undefined;
};

export const getLineageFetchKey = (
  fqn: string,
  entityType: string,
  config: LineageConfig | undefined,
  queryFilter: string,
  timeFilter: LineageTimeRange
) =>
  JSON.stringify({
    downstreamDepth: config?.downstreamDepth,
    endTime: timeFilter.endTime,
    entityType,
    fqn,
    nodesPerLayer: config?.nodesPerLayer,
    pipelineViewMode: config?.pipelineViewMode,
    queryFilter,
    startTime: timeFilter.startTime,
    upstreamDepth: config?.upstreamDepth,
  });

interface LineageNodesEdgesResult {
  updatedEdges: Edge[];
  initialNodes: Node[];
  columnsLineageSet: Map<string, Set<string>>;
}

// Reuses the cached edges/nodes when nothing changed, otherwise recomputes
// them from the incoming lineage payload.
export const computeLineageNodesAndEdges = (
  isSameLineageData: boolean,
  isFirstTime: boolean,
  cachedEdgesAndMaps: {
    edges: Edge[];
    columnsHavingLineage: Map<string, Set<string>>;
  },
  cachedNodes: Node[],
  allNodes: LineageNodeType[],
  lineageDataEdges: EdgeDetails[] | undefined,
  entityFqn: string,
  isColumnLevelLineage: boolean
): LineageNodesEdgesResult => {
  if (isSameLineageData) {
    const updatedEdges = isFirstTime
      ? cachedEdgesAndMaps.edges.map((edge) => ({ ...edge, hidden: true }))
      : cachedEdgesAndMaps.edges;

    const initialNodes = isFirstTime
      ? cachedNodes.map((node) => ({ ...node, hidden: true }))
      : cachedNodes;

    return {
      updatedEdges,
      initialNodes,
      columnsLineageSet: cachedEdgesAndMaps.columnsHavingLineage,
    };
  }

  const edgesAndMaps = createEdgesAndEdgeMaps(
    allNodes,
    lineageDataEdges ?? [],
    entityFqn,
    isColumnLevelLineage,
    isFirstTime ? true : undefined
  );

  const initialNodes = createNodes(
    allNodes,
    lineageDataEdges ?? [],
    entityFqn,
    edgesAndMaps.incomingMap,
    edgesAndMaps.outgoingMap,
    isColumnLevelLineage,
    isFirstTime ? true : undefined
  );

  return {
    updatedEdges: edgesAndMaps.edges,
    initialNodes,
    columnsLineageSet: edgesAndMaps.columnsHavingLineage,
  };
};

// Centers the viewport on the requested node (by fqn) or falls back to the
// first visible node.
const focusRecenterNode = (
  fqn: string,
  visibleNodes: Node[],
  activeReactFlowInstance: ReactFlowInstance | undefined,
  zoomValue: number
): void => {
  const nodeToFocus =
    visibleNodes.find((n) => n.data.node.fullyQualifiedName === fqn) ??
    visibleNodes[0];

  if (nodeToFocus) {
    centerNodePosition(nodeToFocus, activeReactFlowInstance, zoomValue);
  }
};

// React Flow can take several frames to apply thousands of new positions, and
// fitting before that fits the previous drawing (the preview's).
const MAX_FRAMES_TO_APPLY_POSITIONS = 120;

const waitForPositions = async (
  drawnNodes: Node[],
  activeReactFlowInstance: ReactFlowInstance | undefined
) => {
  const last = drawnNodes[drawnNodes.length - 1];
  const isApplied = () => {
    const position =
      last && activeReactFlowInstance?.getNode(last.id)?.position;

    return (
      !position ||
      (position.x === last.position.x && position.y === last.position.y)
    );
  };
  for (
    let frame = 0;
    frame < MAX_FRAMES_TO_APPLY_POSITIONS && (frame < 2 || !isApplied());
    frame++
  ) {
    await new Promise((resolve) => requestAnimationFrame(resolve));
  }

  return isApplied();
};

// Fits the whole graph once React Flow has the new positions, capped at the
// default zoom so a small graph is not blown up. A newer drawing that started
// or landed during the wait owns the view, so this one is not fitted.
const fitLineageIntoView = async (
  drawnNodes: Node[],
  activeReactFlowInstance: ReactFlowInstance | undefined,
  maxZoom: number,
  isCurrent: () => boolean
): Promise<void> => {
  const isApplied = await waitForPositions(drawnNodes, activeReactFlowInstance);
  if (isApplied && isCurrent()) {
    activeReactFlowInstance?.fitView({
      padding: 0.2,
      maxZoom,
      duration: ZOOM_TRANSITION_DURATION,
    });
  }
};

// The lineage's nodes and its root entity, each once.
export const getUniqueLineageNodes = (lineage: EntityLineageResponse) =>
  uniqBy(
    [...(lineage.nodes ?? []), ...(lineage.entity ? [lineage.entity] : [])],
    'id'
  );

export type PendingRedraw = {
  lineageData: EntityLineageResponse;
  recenter?: string | boolean;
  isFirstTime: boolean;
  activeReactFlowInstance?: ReactFlowInstance;
  done: Promise<void>;
};

// Centers on the requested node (by fqn), or fits the drawn graph when
// `recenter` is true. Hidden nodes are not drawn yet, so they are skipped.
export const recenterLineage = async (
  recenter: string | boolean | undefined,
  drawnNodes: Node[],
  activeReactFlowInstance: ReactFlowInstance | undefined,
  zoomValue: number,
  isCurrent: () => boolean = () => true
): Promise<void> => {
  if (typeof recenter === 'string') {
    if (isCurrent()) {
      focusRecenterNode(
        recenter,
        drawnNodes.filter((node) => !node.hidden),
        activeReactFlowInstance,
        zoomValue
      );
    }
  } else if (recenter === true) {
    await fitLineageIntoView(
      drawnNodes,
      activeReactFlowInstance,
      zoomValue,
      isCurrent
    );
  }
};

// Only the depth in the requested direction is fetched; the opposite
// direction is capped at 0 so the API returns a single level of children.
export const getDirectionalDepthConfig = (
  direction: LineageDirection,
  depth: number
): { upstreamDepth: number; downstreamDepth: number } => ({
  upstreamDepth: direction === LineageDirection.Upstream ? depth : 0,
  downstreamDepth: direction === LineageDirection.Downstream ? depth : 0,
});

export const mapNodesByFqn = (
  nodesList: LineageNodeType[]
): Record<string, NodeData> => {
  const result: Record<string, NodeData> = {};
  for (const node of nodesList) {
    result[node.fullyQualifiedName ?? ''] = {
      entity: node,
      paging: node.paging ?? {
        entityDownstreamCount: 0,
        entityUpstreamCount: 0,
      },
    };
  }

  return result;
};

export const computeUniqueNodes = (
  existingNodes: LineageNodeType[] | undefined,
  newNodes: LineageNodeType[] | undefined
): LineageNodeType[] => {
  const existingFqnSet = new Set(
    (existingNodes ?? []).map((n) => n.fullyQualifiedName)
  );

  return [
    ...(existingNodes ?? []),
    ...(newNodes ?? []).filter(
      (nNode) => !existingFqnSet.has(nNode.fullyQualifiedName)
    ),
  ];
};

export const markExpandPerformed = (
  currentNode: LineageNodeType | undefined,
  direction: LineageDirection
): void => {
  if (!currentNode) {
    return;
  }
  if (direction === LineageDirection.Upstream) {
    currentNode.upstreamExpandPerformed = true;
  } else {
    currentNode.downstreamExpandPerformed = true;
  }
};

export const trackColumnConnectionHandles = (
  params: Edge | Connection,
  tracedColumns: Set<string>,
  addTracedColumns: (column: string) => void
): void => {
  if (!tracedColumns.has(params.sourceHandle as string)) {
    addTracedColumns(params.sourceHandle as string);
  }
  if (!tracedColumns.has(params.targetHandle as string)) {
    addTracedColumns(params.targetHandle as string);
  }
};

export const buildColumnLineageDetails = (
  params: Edge | Connection,
  currentEdge: EdgeDetails | undefined,
  columnConnection: boolean
): {
  updatedColumns: ColumnLineage[];
  lineageDetails: LineageDetails | undefined;
} => {
  if (!columnConnection || !currentEdge) {
    return { updatedColumns: [], lineageDetails: undefined };
  }

  const updatedColumns = getUpdatedColumnsFromEdge(params, currentEdge);

  const lineageDetails: LineageDetails = {
    pipeline: currentEdge.pipeline
      ? getEntityReferenceFromEntity(
          currentEdge.pipeline,
          currentEdge.pipelineEntityType ?? EntityType.PIPELINE
        )
      : undefined,
    columnsLineage: updatedColumns,
    description: currentEdge?.description ?? '',
    sqlQuery: currentEdge?.sqlQuery,
    tempLineageTables: currentEdge.tempLineageTables,
  };

  return { updatedColumns, lineageDetails };
};

interface PlatformViewFetchArgs {
  fqn: string;
  type: string;
}

interface EntityFetchContext {
  entity: SourceType;
  entityFqn: string;
  entityType: string;
}

export const resolveEntityFetchContext = (
  entity: SourceType | undefined,
  entityFqn: string | undefined,
  entityType: string | undefined
): EntityFetchContext | undefined =>
  entity && entityFqn && entityType
    ? { entity, entityFqn, entityType }
    : undefined;

const resolveServiceFetchArgs = (
  entity: SourceType | undefined
): PlatformViewFetchArgs | undefined => {
  if (!entity?.service) {
    return undefined;
  }

  return {
    fqn: entity.service.fullyQualifiedName ?? '',
    type: entity.service.type,
  };
};

const resolveDomainFetchArgs = (
  entity: SourceType | undefined
): PlatformViewFetchArgs | undefined => {
  if (isEmpty(entity?.domains)) {
    return undefined;
  }

  return {
    fqn: entity?.domains?.[0]?.fullyQualifiedName ?? '',
    type: entity?.domains?.[0]?.type ?? '',
  };
};

const resolveDataProductFetchArgs = (
  entity: SourceType | undefined
): PlatformViewFetchArgs | undefined => {
  const dataProducts = (entity as Table)?.dataProducts ?? [];
  if (dataProducts.length === 0) {
    return undefined;
  }

  return {
    fqn: dataProducts[0]?.fullyQualifiedName ?? '',
    type: dataProducts[0]?.type ?? '',
  };
};

// Only one of Service / Domain / DataProduct platform views is active at a
// time; resolves the fetch args for whichever one is currently selected.
export const resolvePlatformViewEntityFetchArgs = (
  platformView: LineagePlatformView,
  entity: SourceType | undefined
): PlatformViewFetchArgs | undefined => {
  if (platformView === LineagePlatformView.Service) {
    return resolveServiceFetchArgs(entity);
  }
  if (platformView === LineagePlatformView.Domain) {
    return resolveDomainFetchArgs(entity);
  }
  if (platformView === LineagePlatformView.DataProduct) {
    return resolveDataProductFetchArgs(entity);
  }

  return undefined;
};
