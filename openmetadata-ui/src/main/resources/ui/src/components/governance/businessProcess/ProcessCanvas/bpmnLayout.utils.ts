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

import { Edge, Node } from 'reactflow';
import {
  applyFlowchartLayout,
  NodeSize,
} from '../../../../utils/WorkflowLayout';
import {
  Bounds,
  BpmnDiagram,
  DiEdge,
  DiShape,
  EdgeInfo,
  GATEWAY_KINDS,
  Point,
  ShapeInfo,
  ShapeKind,
  SUB_PROCESS_KINDS,
} from './bpmn.types';

export const POOL_HEADER = 30;
const SCOPE_PADDING = 20;
const POOL_GAP = 40;
const BOUNDARY_SLOT = 40;

const SIZE_BY_GROUP: Record<string, NodeSize> = {
  event: { width: 36, height: 36 },
  gateway: { width: 50, height: 50 },
  dataObject: { width: 36, height: 50 },
  dataStore: { width: 50, height: 50 },
  annotation: { width: 100, height: 30 },
  group: { width: 200, height: 100 },
  activity: { width: 100, height: 80 },
};

const sizeGroup = (kind: ShapeKind): string => {
  if (kind.endsWith('Event')) {
    return 'event';
  }
  if ((GATEWAY_KINDS as readonly string[]).includes(kind)) {
    return 'gateway';
  }
  if (kind === 'dataStore' || kind === 'dataStoreReference') {
    return 'dataStore';
  }
  if (kind.startsWith('data')) {
    return 'dataObject';
  }
  if (kind === 'textAnnotation') {
    return 'annotation';
  }

  return kind === 'group' ? 'group' : 'activity';
};

export const defaultSize = (kind: ShapeKind): NodeSize =>
  SIZE_BY_GROUP[sizeGroup(kind)];

export const unionBounds = (items: readonly Bounds[]): Bounds => {
  if (items.length === 0) {
    return { x: 0, y: 0, width: 0, height: 0 };
  }
  const minX = Math.min(...items.map((b) => b.x));
  const minY = Math.min(...items.map((b) => b.y));
  const maxX = Math.max(...items.map((b) => b.x + b.width));
  const maxY = Math.max(...items.map((b) => b.y + b.height));

  return { x: minX, y: minY, width: maxX - minX, height: maxY - minY };
};

const center = (b: Bounds): Point => ({
  x: b.x + b.width / 2,
  y: b.y + b.height / 2,
});

const simplify = (points: Point[]): Point[] =>
  points.filter((p, i) => {
    const [prev, next] = [points[i - 1], points[i + 1]];
    if (!prev || !next) {
      return !prev || p.x !== prev.x || p.y !== prev.y;
    }
    const straightX = prev.x === p.x && p.x === next.x;
    const straightY = prev.y === p.y && p.y === next.y;

    return !straightX && !straightY;
  });

/** Orthogonal route between two boxes; left to right when they are ordered that way, else top to bottom. */
export const routeEdge = (source: Bounds, target: Bounds): Point[] => {
  const s = center(source);
  const t = center(target);
  if (target.x >= source.x + source.width) {
    const midX = (source.x + source.width + target.x) / 2;

    return simplify([
      { x: source.x + source.width, y: s.y },
      { x: midX, y: s.y },
      { x: midX, y: t.y },
      { x: target.x, y: t.y },
    ]);
  }
  const down = target.y >= source.y + source.height;
  const startY = down ? source.y + source.height : source.y;
  const endY = down ? target.y : target.y + target.height;
  const midY = (startY + endY) / 2;

  return simplify([
    { x: s.x, y: startY },
    { x: s.x, y: midY },
    { x: t.x, y: midY },
    { x: t.x, y: endY },
  ]);
};

interface Placed {
  rel: Map<string, Bounds>;
  width: number;
  height: number;
}

const isSubProcess = (kind: ShapeKind) =>
  (SUB_PROCESS_KINDS as readonly string[]).includes(kind);

const isContainer = (kind: ShapeKind) =>
  kind === 'participant' || kind === 'lane';

const isLaidOut = (s: ShapeInfo) =>
  !isContainer(s.kind) && s.attachedToId === undefined;

const translate = (b: Bounds, dx: number, dy: number): Bounds => ({
  ...b,
  x: b.x + dx,
  y: b.y + dy,
});

const placeScope = (
  members: readonly ShapeInfo[],
  childrenOf: (id: string) => readonly ShapeInfo[],
  flows: readonly EdgeInfo[],
  boundaryOf: (id: string) => readonly ShapeInfo[]
): Placed => {
  const nested = new Map<string, Placed>();
  const sizes = new Map<string, NodeSize>();
  members.forEach((m) => {
    const inner = isSubProcess(m.kind) ? childrenOf(m.id) : [];
    if (inner.length === 0) {
      sizes.set(m.id, defaultSize(m.kind));

      return;
    }
    const sub = placeScope(inner, childrenOf, flows, boundaryOf);
    nested.set(m.id, sub);
    sizes.set(m.id, {
      width: sub.width + 2 * SCOPE_PADDING,
      height: sub.height + 2 * SCOPE_PADDING,
    });
  });

  const ids = new Set(members.map((m) => m.id));
  const nodes: Node[] = members.map((m) => ({
    id: m.id,
    position: { x: 0, y: 0 },
    data: {},
  }));
  const inScope = (id?: string): id is string =>
    id !== undefined && ids.has(id);
  const edges: Edge[] = flows.flatMap((f) =>
    f.kind !== 'messageFlow' && inScope(f.sourceId) && inScope(f.targetId)
      ? [{ id: f.id, source: f.sourceId, target: f.targetId }]
      : []
  );

  const { nodes: laid } = applyFlowchartLayout(
    nodes,
    edges,
    (n) => sizes.get(n.id) ?? SIZE_BY_GROUP.activity
  );

  const minX = Math.min(...laid.map((n) => n.position.x));
  const minY = Math.min(...laid.map((n) => n.position.y));
  const rel = new Map<string, Bounds>();
  laid.forEach((n) => {
    const size = sizes.get(n.id) as NodeSize;
    const box = {
      x: n.position.x - minX,
      y: n.position.y - minY,
      ...size,
    };
    rel.set(n.id, box);
    nested
      .get(n.id)
      ?.rel.forEach((inner, id) =>
        rel.set(
          id,
          translate(inner, box.x + SCOPE_PADDING, box.y + SCOPE_PADDING)
        )
      );
  });
  members.forEach((m) =>
    boundaryOf(m.id).forEach((b, i) => {
      const host = rel.get(m.id) as Bounds;
      const size = defaultSize(b.kind);
      rel.set(b.id, {
        x: host.x + 10 + i * BOUNDARY_SLOT,
        y: host.y + host.height - size.height / 2,
        ...size,
      });
    })
  );

  const all = unionBounds([...rel.values()]);

  return { rel, width: all.x + all.width, height: all.y + all.height };
};

/**
 * Lays out a document that has no BPMNDI: one dagre pass per process (nested
 * scopes first), processes stacked as pools, lanes as bands around their members.
 */
export const layoutModel = (
  shapes: ReadonlyMap<string, ShapeInfo>,
  edges: ReadonlyMap<string, EdgeInfo>
): BpmnDiagram => {
  const all = [...shapes.values()];
  const flows = [...edges.values()];
  const childrenOf = (id: string) =>
    all.filter((s) => s.parentId === id && isLaidOut(s));
  const boundaryOf = (id: string) => all.filter((s) => s.attachedToId === id);

  const processIds = [
    ...new Set(
      all
        .filter((s) => s.kind !== 'lane' && s.processId)
        .map((s) => s.processId as string)
    ),
  ];
  const placed: Record<string, Bounds> = {};
  const pools: DiShape[] = [];
  const laneBounds = new Map<string, Bounds[]>();
  let offsetY = 0;
  let poolWidth = 0;
  const rows = processIds.map((processId) => {
    const members = all.filter(
      (s) => s.processId === processId && !s.parentId && isLaidOut(s)
    );
    const scope = placeScope(members, childrenOf, flows, boundaryOf);
    const participant = all.find(
      (s) => s.kind === 'participant' && s.processId === processId
    );
    const inset = participant ? POOL_HEADER + SCOPE_PADDING : 0;
    const top = participant ? SCOPE_PADDING : 0;
    const row = { processId, scope, participant, inset, top, offsetY };
    poolWidth = Math.max(poolWidth, scope.width + inset + SCOPE_PADDING);
    offsetY += scope.height + 2 * top + POOL_GAP;

    return row;
  });

  rows.forEach(({ scope, participant, inset, top, offsetY: y0 }) => {
    scope.rel.forEach((b, id) => {
      placed[id] = translate(b, inset, y0 + top);
    });
    if (participant) {
      pools.push({
        elementId: participant.id,
        bounds: {
          x: 0,
          y: y0,
          width: poolWidth,
          height: scope.height + 2 * top,
        },
        isExpanded: true,
        isHorizontal: true,
        isMarkerVisible: false,
      });
    }
  });

  all
    .filter((s) => s.kind === 'lane')
    .forEach((lane) => {
      const members = all
        .filter((s) => s.laneIds.includes(lane.id) && placed[s.id])
        .map((s) => placed[s.id]);
      laneBounds.set(lane.id, members);
    });
  const lanes: DiShape[] = [];
  laneBounds.forEach((members, id) => {
    const pool = pools.find(
      (p) => shapes.get(p.elementId)?.processId === shapes.get(id)?.processId
    );
    if (members.length === 0 || !pool) {
      return;
    }
    const span = unionBounds(members);
    lanes.push({
      elementId: id,
      bounds: {
        x: pool.bounds.x + POOL_HEADER,
        y: span.y - SCOPE_PADDING / 2,
        width: pool.bounds.width - POOL_HEADER,
        height: span.height + SCOPE_PADDING,
      },
      isExpanded: true,
      isHorizontal: true,
      isMarkerVisible: false,
    });
  });

  const nodeShapes: DiShape[] = Object.entries(placed).map(
    ([elementId, bounds]) => ({
      elementId,
      bounds,
      isExpanded: isSubProcess(shapes.get(elementId)?.kind as ShapeKind),
      isHorizontal: true,
      isMarkerVisible: false,
    })
  );
  const diEdges: DiEdge[] = flows.flatMap((f) => {
    const s = f.sourceId ? placed[f.sourceId] : undefined;
    const t = f.targetId ? placed[f.targetId] : undefined;

    return s && t ? [{ elementId: f.id, points: routeEdge(s, t) }] : [];
  });
  const diShapes = [...pools, ...lanes, ...nodeShapes];

  return {
    id: 'generated',
    shapes: diShapes,
    edges: diEdges,
    bounds: unionBounds([
      ...diShapes.map((s) => s.bounds),
      ...diEdges.flatMap((e) =>
        e.points.map((p) => ({ x: p.x, y: p.y, width: 0, height: 0 }))
      ),
    ]),
  };
};
