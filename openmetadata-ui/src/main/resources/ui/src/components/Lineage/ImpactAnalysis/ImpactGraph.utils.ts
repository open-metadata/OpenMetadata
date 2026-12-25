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
import { chunk, groupBy } from 'lodash';
import { MarkerType, Position, type Edge, type Node } from 'reactflow';
import {
  ImpactResult,
  type EsLineageData,
} from '../../../generated/api/lineage/lineageAnswer';
import { LineageDirection } from '../../../generated/api/lineage/lineageQuery';
import type { EntityReference } from '../../../generated/type/entityReference';
import { getEntityName } from '../../../utils/EntityNameUtils';
import type { ImpactAnswer, ImpactRow } from './ImpactAnalysis.types';
import { getColumnName } from './ImpactAnalysis.utils';

export const IMPACT_NODE_WIDTH = 260;
const DEPTH_GAP = 140;
const ASSET_GAP = 24;
const ASSET_HEIGHT = 64;
const COLUMN_HEIGHT = 20;
const FEWEST_ASSETS_IN_COLUMN = 12;

/** A node with more columns than this is taller than the screen. The rest are counted. */
export const MAX_COLUMNS_IN_NODE = 10;

export interface ImpactNodeData {
  name: string;
  type: string;
  /** Not set for the asset the analysis starts at. */
  row?: ImpactRow;
  columns: { fqn: string; name: string }[];
  columnCount: number;
  direction: LineageDirection;
}

const EDGE_COLORS: Record<ImpactResult, string> = {
  [ImpactResult.Affected]: 'var(--tw-color-fg-error-primary)',
  [ImpactResult.PossiblyAffected]: 'var(--tw-color-fg-warning-primary)',
  [ImpactResult.NoRecordedUse]: 'var(--tw-color-fg-quaternary)',
};

const getStartColumns = (rows: ImpactRow[], rootFqn: string) => [
  ...new Set(
    rows
      .flatMap(({ columns }) => columns ?? [])
      .flatMap(({ from }) => from ?? [])
      .filter((column) => column.startsWith(`${rootFqn}.`))
  ),
];

const toNode = (
  id: string,
  data: Omit<ImpactNodeData, 'columns' | 'columnCount'>,
  { fqn, columns }: { fqn: string; columns: string[] }
): Node<ImpactNodeData> => ({
  id,
  type: 'impact',
  position: { x: 0, y: 0 },
  sourcePosition: Position.Right,
  targetPosition: Position.Left,
  data: {
    ...data,
    columnCount: columns.length,
    columns: columns.slice(0, MAX_COLUMNS_IN_NODE).map((column) => ({
      fqn: column,
      name: getColumnName(column, fqn),
    })),
  },
});

const heightOf = ({ data }: Node<ImpactNodeData>) =>
  ASSET_HEIGHT + data.columns.length * COLUMN_HEIGHT;

/** Nodes are wider than high, so more of them go under each other than beside. */
const assetsInColumn = (assets: number) =>
  Math.max(FEWEST_ASSETS_IN_COLUMN, Math.ceil(Math.sqrt(assets) * 1.8));

/** One node under the other, centred on the middle of the drawing. */
const placeColumn = (nodes: Node<ImpactNodeData>[], x: number) => {
  const height = nodes.reduce(
    (sum, node) => sum + heightOf(node) + ASSET_GAP,
    -ASSET_GAP
  );
  let y = -height / 2;

  return nodes.map((node) => {
    const placed = { ...node, position: { x, y } };
    y += heightOf(node) + ASSET_GAP;

    return placed;
  });
};

/**
 * The assets of one depth stand together, in as many columns as they need. The
 * next depth starts after the last of them.
 */
const placeByDepth = (
  nodes: Node<ImpactNodeData>[],
  direction: LineageDirection
) => {
  const byDepth = groupBy(nodes, ({ data }) => data.row?.depth ?? 0);
  const sign = direction === LineageDirection.Downstream ? 1 : -1;
  let x = 0;

  return Object.keys(byDepth)
    .map(Number)
    .sort((one, other) => one - other)
    .flatMap((depth) => {
      const columns = chunk(
        byDepth[depth],
        assetsInColumn(byDepth[depth].length)
      );
      const placed = columns.flatMap((column, index) =>
        placeColumn(
          column,
          sign * (x + index * (IMPACT_NODE_WIDTH + ASSET_GAP))
        )
      );
      x += columns.length * (IMPACT_NODE_WIDTH + ASSET_GAP) + DEPTH_GAP;

      return placed;
    });
};

const styleOf = (row?: ImpactRow) => {
  const color = EDGE_COLORS[row?.result ?? ImpactResult.NoRecordedUse];

  return {
    style: { stroke: color },
    markerEnd: { type: MarkerType.ArrowClosed, color },
  };
};

const getAssetEdges = (
  edges: EsLineageData[],
  rows: Map<string, ImpactRow>,
  direction: LineageDirection
): Edge[] =>
  edges.flatMap(({ fromEntity, toEntity }) =>
    fromEntity?.id && toEntity?.id
      ? [
          {
            id: `${fromEntity.id}-${toEntity.id}`,
            source: fromEntity.id,
            target: toEntity.id,
            ...styleOf(
              rows.get(
                direction === LineageDirection.Downstream
                  ? toEntity.id
                  : fromEntity.id
              )
            ),
          },
        ]
      : []
  );

const getColumnEdges = (
  nodes: Node<ImpactNodeData>[],
  direction: LineageDirection
): Edge[] => {
  const nodeOfColumn = new Map(
    nodes.flatMap(({ id, data }) =>
      data.columns.map(({ fqn }) => [fqn, id] as const)
    )
  );

  return nodes.flatMap(({ id, data: { row } }) =>
    (row?.columns ?? []).flatMap(({ name = '', from = [] }) =>
      from
        .filter((near) => nodeOfColumn.has(near) && nodeOfColumn.has(name))
        .map((near) => {
          const nearNode = nodeOfColumn.get(near) ?? '';
          const isDownstream = direction === LineageDirection.Downstream;

          return {
            id: `${near}-${name}`,
            source: isDownstream ? nearNode : id,
            sourceHandle: isDownstream ? near : name,
            target: isDownstream ? id : nearNode,
            targetHandle: isDownstream ? name : near,
            ...styleOf(row),
          };
        })
    )
  );
};

/** The answer as a drawing: assets by depth, with lines between assets or between columns. */
export const getImpactDrawing = (
  answer: ImpactAnswer,
  root: EntityReference,
  { direction, byColumn }: { direction: LineageDirection; byColumn: boolean }
): { nodes: Node<ImpactNodeData>[]; edges: Edge[] } => {
  const rootFqn = root.fullyQualifiedName ?? '';
  const nodes = placeByDepth(
    [
      toNode(
        root.id,
        { name: getEntityName(root), type: root.type, direction },
        {
          fqn: rootFqn,
          columns: byColumn ? getStartColumns(answer.data, rootFqn) : [],
        }
      ),
      ...answer.data.map((row) =>
        toNode(
          row.asset.id,
          {
            name: getEntityName(row.asset),
            type: row.asset.entityType,
            row,
            direction,
          },
          {
            fqn: row.asset.fullyQualifiedName,
            columns: byColumn
              ? (row.columns ?? []).map(({ name = '' }) => name)
              : [],
          }
        )
      ),
    ],
    direction
  );
  const rows = new Map(answer.data.map((row) => [row.asset.id, row]));
  const columnEdges = byColumn ? getColumnEdges(nodes, direction) : [];
  const joined = new Set(
    columnEdges.map(({ source, target }) => `${source}-${target}`)
  );
  // Assets without a line between their columns still get one between themselves,
  // so an edge that records no columns is not lost.
  const assetEdges = getAssetEdges(answer.edges ?? [], rows, direction).filter(
    ({ id }) => !joined.has(id)
  );

  return { nodes, edges: [...assetEdges, ...columnEdges] };
};
