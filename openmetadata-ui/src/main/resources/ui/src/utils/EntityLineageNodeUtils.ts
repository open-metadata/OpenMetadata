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

import { isEqual, isUndefined, omit, pick, uniqWith } from 'lodash';
import type { Edge, Node } from 'reactflow';
import {
  getConnectedEdges,
  getIncomers,
  getOutgoers,
  isNode,
  Position,
} from 'reactflow';
import type { LineageEntityReference } from '../components/Lineage/Lineage.interface';
import {
  DATATYPES_HAVING_SUBFIELDS,
  NODE_HEIGHT,
  NODE_WIDTH,
} from '../constants/Lineage.constants';
import { EntityLineageNodeType, EntityType } from '../enums/entity.enum';
import { LineageDirection } from '../generated/api/lineage/lineageDirection';
import type { APIEndpoint } from '../generated/entity/data/apiEndpoint';
import type { Container } from '../generated/entity/data/container';
import type { SearchIndex } from '../generated/entity/data/searchIndex';
import type { Table } from '../generated/entity/data/table';
import type { Topic } from '../generated/entity/data/topic';
import type { EntityReference } from '../generated/type/entityReference';
import { LineagePlatformView } from '../hooks/lineage/types';
import type {
  EdgeDetails,
  EntityChildren,
  Flatten,
  LineageNodeType,
  LineagePagingInfo,
} from '../interface/lineage.interface';
import { isDeleted } from './EntityStatusUtils';
import { t } from './i18next/LocalUtil';

type EntityChildrenMapping = {
  data: EntityChildren;
  label: string;
  singularLabel: string;
  childrenCount: number;
};

const getTableEntityChildren = (
  node: LineageNodeType
): EntityChildrenMapping => ({
  data: node.flattenChildren ?? node.columns ?? [],
  label: t('label.column-plural'),
  singularLabel: t('label.column'),
  childrenCount: node.columns?.length ?? 0,
});

const getDashboardEntityChildren = (
  node: LineageNodeType
): EntityChildrenMapping => ({
  data: node.charts ?? [],
  label: t('label.chart-plural'),
  singularLabel: t('label.chart'),
  childrenCount: node.charts?.length ?? 0,
});

const getMlModelEntityChildren = (
  node: LineageNodeType
): EntityChildrenMapping => ({
  data: node.mlFeatures ?? [],
  label: t('label.feature-plural'),
  singularLabel: t('label.feature'),
  childrenCount: node.mlFeatures?.length ?? 0,
});

const getContainerEntityChildren = (
  node: LineageNodeType
): EntityChildrenMapping => ({
  data: node.flattenChildren ?? node.dataModel?.columns ?? [],
  label: t('label.column-plural'),
  singularLabel: t('label.column'),
  childrenCount: node.dataModel?.columns?.length ?? 0,
});

const getTopicEntityChildren = (
  node: LineageNodeType
): EntityChildrenMapping => ({
  data: node.flattenChildren ?? node.messageSchema?.schemaFields ?? [],
  label: t('label.field-plural'),
  singularLabel: t('label.field'),
  childrenCount: node.messageSchema?.schemaFields?.length ?? 0,
});

const getApiEndpointEntityChildren = (
  node: LineageNodeType
): EntityChildrenMapping => ({
  data:
    node.flattenChildren ??
    node?.responseSchema?.schemaFields ??
    node?.requestSchema?.schemaFields ??
    [],
  label: t('label.field-plural'),
  singularLabel: t('label.field'),
  childrenCount:
    node?.responseSchema?.schemaFields?.length ??
    node?.requestSchema?.schemaFields?.length ??
    0,
});

const getSearchIndexEntityChildren = (
  node: LineageNodeType
): EntityChildrenMapping => ({
  data: node.flattenChildren ?? node.fields ?? [],
  label: t('label.field-plural'),
  singularLabel: t('label.field'),
  childrenCount: node.fields?.length ?? 0,
});

/**
 * A metric has no columns of its own -- it *is* the leaf a table column feeds,
 * e.g. Total Sales = sum(Sales.Amount). So it exposes itself as its single
 * column-lineage endpoint, keyed by its own FQN like the backend expects.
 * childrenCount stays 0 so the node keeps its compact label with no
 * "1 column" footer outside the column layer.
 */
const getMetricEntityChildren = (
  node: LineageNodeType
): EntityChildrenMapping => ({
  data: [node],
  label: t('label.metric'),
  singularLabel: t('label.metric'),
  childrenCount: 0,
});

const ENTITY_CHILDREN_RESOLVERS: Partial<
  Record<EntityType, (node: LineageNodeType) => EntityChildrenMapping>
> = {
  [EntityType.TABLE]: getTableEntityChildren,
  [EntityType.DASHBOARD]: getDashboardEntityChildren,
  [EntityType.MLMODEL]: getMlModelEntityChildren,
  [EntityType.DASHBOARD_DATA_MODEL]: getTableEntityChildren,
  [EntityType.CONTAINER]: getContainerEntityChildren,
  [EntityType.TOPIC]: getTopicEntityChildren,
  [EntityType.API_ENDPOINT]: getApiEndpointEntityChildren,
  [EntityType.SEARCH_INDEX]: getSearchIndexEntityChildren,
  [EntityType.METRIC]: getMetricEntityChildren,
};

export function getEntityChildrenAndLabel(node: LineageNodeType) {
  if (!node) {
    return {
      children: [],
      childrenHeading: '',
      childHeading: '',
      childrenCount: 0,
    };
  }

  const resolver = ENTITY_CHILDREN_RESOLVERS[node.entityType as EntityType];
  const { data, label, singularLabel, childrenCount } = resolver
    ? resolver(node)
    : { data: [], label: '', singularLabel: '', childrenCount: 0 };

  return {
    children: data,
    childrenHeading: label,
    childHeading: singularLabel,
    childrenCount,
  };
}

export const checkUpstreamDownstream = (id: string, data: EdgeDetails[]) => {
  const hasUpstream = data.some((edge: EdgeDetails) => edge.toEntity.id === id);

  const hasDownstream = data.some(
    (edge: EdgeDetails) => edge.fromEntity.id === id
  );

  return { hasUpstream, hasDownstream };
};

const groupEdgesByFqn = (
  edges: EdgeDetails[],
  endpoint: 'fromEntity' | 'toEntity'
) => {
  const grouped = new Map<string | undefined, EdgeDetails[]>();
  edges.forEach((edge) => {
    const fqn = edge[endpoint].fullyQualifiedName;
    const group = grouped.get(fqn);
    if (group) {
      group.push(edge);
    } else {
      grouped.set(fqn, [edge]);
    }
  });

  return grouped;
};

export function getUpstreamDownstreamNodesEdges(
  edges: EdgeDetails[],
  nodes: EntityReference[],
  currentNode: string
) {
  const downstreamEdges: EdgeDetails[] = [];
  const upstreamEdges: EdgeDetails[] = [];
  const downstreamNodes: EntityReference[] = [];
  const upstreamNodes: EntityReference[] = [];

  // Lookups are indexed up front: scanning every node and edge per visited
  // node is quadratic and froze large lineage graphs (#34904).
  const nodesByFqn = new Map<string | undefined, EntityReference>();
  nodes.forEach((node) => {
    if (!nodesByFqn.has(node.fullyQualifiedName)) {
      nodesByFqn.set(node.fullyQualifiedName, node);
    }
  });
  const edgesByFromFqn = groupEdgesByFqn(edges, 'fromEntity');
  const edgesByToFqn = groupEdgesByFqn(edges, 'toEntity');

  const activeNode = nodesByFqn.get(currentNode);

  if (!activeNode) {
    return { downstreamEdges, upstreamEdges, downstreamNodes, upstreamNodes };
  }

  const visitedDownstream = new Set<EntityReference>();
  const visitedUpstream = new Set<EntityReference>();

  function findDownstream(node: EntityReference) {
    const directDownstream = edgesByFromFqn.get(node.fullyQualifiedName) ?? [];
    directDownstream.forEach((edge) => downstreamEdges.push(edge));
    directDownstream.forEach((edge) => {
      const toNode = nodesByFqn.get(edge.toEntity.fullyQualifiedName);
      if (!isUndefined(toNode) && !visitedDownstream.has(toNode)) {
        visitedDownstream.add(toNode);
        downstreamNodes.push(toNode);
        findDownstream(toNode);
      }
    });
  }

  function findUpstream(node: EntityReference) {
    const directUpstream = edgesByToFqn.get(node.fullyQualifiedName) ?? [];
    directUpstream.forEach((edge) => upstreamEdges.push(edge));
    directUpstream.forEach((edge) => {
      const fromNode = nodesByFqn.get(edge.fromEntity.fullyQualifiedName);
      if (!isUndefined(fromNode) && !visitedUpstream.has(fromNode)) {
        visitedUpstream.add(fromNode);
        upstreamNodes.push(fromNode);
        findUpstream(fromNode);
      }
    });
  }

  findDownstream(activeNode);
  findUpstream(activeNode);

  return { downstreamEdges, upstreamEdges, downstreamNodes, upstreamNodes };
}

const getTracedNode = (
  node: Node,
  nodes: Node[],
  edges: Edge[],
  isIncomer: boolean
) => {
  if (!isNode(node)) {
    return [];
  }

  const tracedEdgeIds = new Set<string>();

  for (const e of edges) {
    const id = isIncomer ? e.target : e.source;
    if (id === node.id) {
      const targetId = isIncomer ? e.source : e.target;

      const matches = /([\w-^]+)__([\w-]+)/.exec(targetId);
      tracedEdgeIds.add(matches ? matches[1] : targetId);
    }
  }

  return nodes.filter((n) => tracedEdgeIds.has(n.id));
};

// Appends every newly visited node to the caller's accumulator. Kept separate
// from the traversal so each stays a single, readable loop.
const collectTracedNodes = (
  visitedNodeIds: Set<string>,
  nodes: Node[],
  prevTraced: Node[]
) => {
  for (const nodeId of visitedNodeIds) {
    if (prevTraced.some((n) => n.id === nodeId)) {
      continue;
    }
    const tracedNode = nodes.find((n) => n.id === nodeId);
    if (tracedNode) {
      prevTraced.push(tracedNode);
    }
  }
};

export const getAllTracedNodes = (
  node: Node,
  nodes: Node[],
  edges: Edge[],
  prevTraced = [] as Node[],
  isIncomer: boolean
) => {
  const visitedNodeIds = new Set<string>(prevTraced.map((n) => n.id));
  const result: Node[] = [];

  const queue: Node[] = [node];

  while (queue.length > 0) {
    const currentNode = queue.shift();
    if (!currentNode) {
      break;
    }

    if (currentNode !== node) {
      result.push(currentNode);
    }

    const connectedNodes = getTracedNode(currentNode, nodes, edges, isIncomer);

    for (const connectedNode of connectedNodes) {
      if (!visitedNodeIds.has(connectedNode.id)) {
        visitedNodeIds.add(connectedNode.id);
        queue.push(connectedNode);
      }
    }
  }

  collectTracedNodes(visitedNodeIds, nodes, prevTraced);

  return result;
};

const checkTarget = (edgesObj: Edge[], id: string) => {
  return edgesObj.filter((ed) => {
    return ed.target !== id;
  });
};

const checkSource = (edgesObj: Edge[], id: string) => {
  return edgesObj.filter((ed) => {
    return ed.source !== id;
  });
};

const getOutgoersAndConnectedEdges = (
  node: Node,
  allNodes: Node[],
  allEdges: Edge[],
  currentNodeID: string
) => {
  const outgoers = getOutgoers(node, allNodes, allEdges);
  const connectedEdges = checkTarget(
    getConnectedEdges([node], allEdges),
    currentNodeID
  );

  return { outgoers, connectedEdges };
};

const getIncomersAndConnectedEdges = (
  node: Node,
  allNodes: Node[],
  allEdges: Edge[],
  currentNodeID: string
) => {
  const outgoers = getIncomers(node, allNodes, allEdges);
  const connectedEdges = checkSource(
    getConnectedEdges([node], allEdges),
    currentNodeID
  );

  return { outgoers, connectedEdges };
};

export const getConnectedNodesEdges = (
  selectedNode: Node,
  nodes: Node[],
  edges: Edge[],
  direction: LineageDirection
): { nodes: Node[]; edges: Edge[]; nodeFqn: string[] } => {
  const visitedNodes = new Set();
  const outgoers: Node[] = [];
  const connectedEdges: Edge[] = [];
  const stack: Node[] = [selectedNode];
  const currentNodeID = selectedNode.id;

  while (stack.length > 0) {
    const currentNode = stack.pop();
    if (currentNode && !visitedNodes.has(currentNode.id)) {
      visitedNodes.add(currentNode.id);

      const { outgoers: childNodes, connectedEdges: childEdges } =
        direction === LineageDirection.Downstream
          ? getOutgoersAndConnectedEdges(
              currentNode,
              nodes,
              edges,
              currentNodeID
            )
          : getIncomersAndConnectedEdges(
              currentNode,
              nodes,
              edges,
              currentNodeID
            );

      const finalNodes = childNodes.filter((node) => node.data.nodeDepth !== 0);

      stack.push(...finalNodes);
      outgoers.push(...finalNodes);
      connectedEdges.push(...childEdges);
    }
  }

  const childNodeFqn = outgoers.map(
    (node) => node.data.node.fullyQualifiedName
  );

  return {
    nodes: outgoers,
    edges: uniqWith(connectedEdges, isEqual),
    nodeFqn: childNodeFqn,
  };
};

const flattenColumn = <T extends { children?: T[]; dataType: string }>(
  column: T,
  depth: number
): Flatten<T>[] => {
  const result: Flatten<T>[] = [
    { ...omit(column, ['children']), depth } as Flatten<T>,
  ];

  if (
    DATATYPES_HAVING_SUBFIELDS.includes(column.dataType) &&
    column.children &&
    column.children.length > 0
  ) {
    for (const child of column.children) {
      result.push(...flattenColumn(child, depth + 1));
    }
  }

  return result;
};

const flatItems = <T extends { children?: T[]; dataType: string }>(
  columns: T[]
) => columns.flatMap((column) => flattenColumn(column as T, 0));

const getTableFlattenChildren = (entity: EntityReference): EntityChildren =>
  flatItems((entity as unknown as Table).columns ?? []);

const getContainerFlattenChildren = (entity: EntityReference): EntityChildren =>
  flatItems((entity as unknown as Container).dataModel?.columns ?? []);

const getTopicFlattenChildren = (entity: EntityReference): EntityChildren =>
  flatItems((entity as unknown as Topic).messageSchema?.schemaFields ?? []);

const getApiEndpointFlattenChildren = (
  entity: EntityReference
): EntityChildren =>
  flatItems(
    (entity as unknown as APIEndpoint).responseSchema?.schemaFields ??
      (entity as unknown as APIEndpoint).requestSchema?.schemaFields ??
      []
  );

const getSearchIndexFlattenChildren = (
  entity: EntityReference
): EntityChildren => flatItems((entity as unknown as SearchIndex).fields ?? []);

const FLATTEN_CHILDREN_RESOLVERS: Partial<
  Record<EntityType, (entity: EntityReference) => EntityChildren>
> = {
  [EntityType.TABLE]: getTableFlattenChildren,
  [EntityType.DASHBOARD_DATA_MODEL]: getTableFlattenChildren,
  [EntityType.CONTAINER]: getContainerFlattenChildren,
  [EntityType.TOPIC]: getTopicFlattenChildren,
  [EntityType.API_ENDPOINT]: getApiEndpointFlattenChildren,
  [EntityType.SEARCH_INDEX]: getSearchIndexFlattenChildren,
};

const getFlattenChildrenFromEntity = (
  entity: EntityReference
): EntityChildren => {
  const entityType = 'entityType' in entity ? entity.entityType : '';
  const resolver = FLATTEN_CHILDREN_RESOLVERS[entityType as EntityType];

  return resolver ? resolver(entity) : [];
};

export const getNodeLineageData = (node: EntityReference) => {
  return {
    ...(pick(node, [
      'id',
      'type',
      'columns',
      'fullyQualifiedName',
      'name',
      'displayName',
      'upstreamLineage',
      'entityType',
      'dataModel',
      'deleted',
      'mlFeatures',
      'charts',
      'messageSchema',
      'responseSchema',
      'requestSchema',
      'fields',
      'serviceType',
      'testSuite',
      'database',
      'databaseSchema',
      'service',
      'lineageSqlQueries',
      // Architecture layers can be assigned by tag.
      // ADR:2026-12-02-lineage-architecture-layers-are-ordered-groups-matched-by-fqn-or-tag
      'tags',
    ]) as unknown as LineageEntityReference),
    flattenChildren: getFlattenChildrenFromEntity(node),
  };
};

// Binary comparison, like the server's keyword sort; localeCompare orders
// accented and other non-ASCII names differently.
const compareCodePoints = (a: string, b: string) =>
  a < b ? -1 : Number(a > b);

const isLoadMoreNode = (node: LineageNodeType) =>
  node.type === EntityLineageNodeType.LOAD_MORE;

/**
 * The drawn order of a parent's children: "Load more" last, the rest in the
 * order the server pages them (lower-cased name), so a next page lands below
 * the children already shown. `getELKLayoutedElements` breaks rank ties by
 * this order and passes it to ELK as `elk.position`, which semiInteractive
 * crossing minimisation keeps
 * (ADR:2026-12-15-lineage-children-page-and-draw-in-name-then-fqnhash-order).
 */
const compareByServerPageOrder = (a: LineageNodeType, b: LineageNodeType) =>
  Number(isLoadMoreNode(a)) - Number(isLoadMoreNode(b)) ||
  compareCodePoints(
    (a.name ?? '').toLowerCase(),
    (b.name ?? '').toLowerCase()
  ) ||
  compareCodePoints(a.fullyQualifiedName ?? '', b.fullyQualifiedName ?? '');

export const createNodes = (
  nodesData: LineageNodeType[],
  edgesData: EdgeDetails[],
  entityFqn: string,
  incomingMap: Map<string, number>,
  outgoingMap: Map<string, number>,
  isExpanded = false,
  hidden?: boolean
) => {
  const uniqueNodesMap = new Map<string, LineageNodeType>();
  nodesData.forEach((node) => {
    if (node?.fullyQualifiedName) {
      uniqueNodesMap.set(node.fullyQualifiedName, node);
    }
  });

  const uniqueNodesData = Array.from(uniqueNodesMap.values()).sort(
    compareByServerPageOrder
  );

  const { upstreamNodes, downstreamNodes } = getUpstreamDownstreamNodesEdges(
    edgesData ?? [],
    uniqueNodesData,
    entityFqn
  );

  const upstreamNodeIds = new Set(upstreamNodes.map((node) => node.id));
  const downstreamNodeIds = new Set(downstreamNodes.map((node) => node.id));

  return uniqueNodesData.map((node) => {
    node.deleted = isDeleted(node.deleted);

    const hasIncoming = incomingMap.has(node.id);
    const hasOutgoing = outgoingMap.has(node.id);
    const isOutputNode = hasIncoming && !hasOutgoing;
    const isInputNode = !hasIncoming && hasOutgoing;

    let type: EntityLineageNodeType | string;
    if (node.type === EntityLineageNodeType.LOAD_MORE) {
      type = node.type;
    } else if (isOutputNode) {
      type = EntityLineageNodeType.OUTPUT;
    } else if (isInputNode) {
      type = EntityLineageNodeType.INPUT;
    } else {
      type = EntityLineageNodeType.DEFAULT;
    }

    const nodeHeight = isExpanded ? 550 : NODE_HEIGHT;

    return {
      id: `${node.id}`,
      sourcePosition: Position.Right,
      targetPosition: Position.Left,
      type,
      className: '',
      data: {
        node,
        nodeDepth: node.nodeDepth,
        isRootNode: entityFqn === node.fullyQualifiedName,
        hasIncomers: incomingMap.has(node.id),
        hasOutgoers: outgoingMap.has(node.id),
        isUpstreamNode: upstreamNodeIds.has(node.id),
        isDownstreamNode: downstreamNodeIds.has(node.id),
      },
      width: NODE_WIDTH,
      height: nodeHeight,
      position: { x: 0, y: 0 },
      ...(hidden && { hidden }),
    };
  });
};

export const removeUnconnectedNodes = (
  edgeData: { fromId: string; toId: string },
  nodes: Node[],
  edges: Edge[]
): Node[] => {
  const targetNode = nodes?.find((n) => edgeData.toId === n.id);
  const sourceNode = nodes?.find((n) => edgeData.fromId === n.id);
  let updatedNodes = [...nodes];

  if (targetNode && sourceNode) {
    const outgoersSourceNode = getOutgoers(sourceNode, nodes, edges);
    const incomersSourceNode = getIncomers(sourceNode, nodes, edges);

    const outgoersTargetNode = getOutgoers(targetNode, nodes, edges);
    const incomersTargetNode = getIncomers(targetNode, nodes, edges);

    if (outgoersSourceNode.length + incomersSourceNode.length <= 1) {
      updatedNodes = updatedNodes.filter((n) => n.id !== sourceNode.id);
    }

    if (outgoersTargetNode.length + incomersTargetNode.length <= 1) {
      updatedNodes = updatedNodes.filter((n) => n.id !== targetNode.id);
    }
  }

  return updatedNodes;
};

export const getEntityTypeFromPlatformView = (
  platformView: LineagePlatformView
): string => {
  switch (platformView) {
    case LineagePlatformView.DataProduct:
      return EntityType.DATA_PRODUCT;
    case LineagePlatformView.Domain:
      return EntityType.DOMAIN;
    default:
      return 'service';
  }
};

export const getEntityCountAtDepth = (
  depthInfo: LineagePagingInfo['upstreamDepthInfo'] | undefined,
  depth: number
) => depthInfo?.find((info) => info.depth === depth)?.entityCount ?? 0;
