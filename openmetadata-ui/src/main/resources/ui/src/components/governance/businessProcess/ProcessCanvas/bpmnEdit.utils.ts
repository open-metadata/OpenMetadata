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

import { upperFirst } from 'lodash';
import { Bounds, Point, ShapeMove, SUB_PROCESS_KINDS } from './bpmn.types';
import {
  ACTIVITY_KINDS,
  AddKind,
  ADD_KIND_SIZES,
  FLOW_NODE_KINDS,
  HEADER_CHILDREN,
  LINK_ELEMENTS,
} from './bpmnEdit.constants';
import { area, containsCenter } from './bpmnFlow.utils';
import {
  boundsOf,
  BPMNDI_NS,
  childrenIn,
  DC_NS,
  DI_NS,
  localPart,
  modelChildren,
  MODEL_NS,
} from './bpmnParse.utils';

const XMLNS_NS = 'http://www.w3.org/2000/xmlns/';
const PREFIXES: Record<string, string> = {
  [MODEL_NS]: 'bpmn',
  [BPMNDI_NS]: 'bpmndi',
  [DC_NS]: 'dc',
  [DI_NS]: 'di',
};
const SUB_PROCESSES: ReadonlySet<string> = new Set(SUB_PROCESS_KINDS);
const DATA_REFERENCES: ReadonlySet<string> = new Set([
  'dataObjectReference',
  'dataStoreReference',
]);
const NOT_FLOW_TARGETS: ReadonlySet<string> = new Set([
  'startEvent',
  'boundaryEvent',
]);
const FLOW_REFS = [...HEADER_CHILDREN, 'incoming', 'outgoing'];

type Attrs = Record<string, string | number>;
type DiKind = 'BPMNShape' | 'BPMNEdge';

const randomSuffix = () =>
  Array.from({ length: 8 }, () =>
    Math.floor(Math.random() * 36).toString(36)
  ).join('');

const isVendor = (el: Element): boolean => {
  for (let p = el.parentElement; p; p = p.parentElement) {
    if (p.localName === 'extensionElements') {
      return true;
    }
  }

  return false;
};

const semantic = (doc: Document): Element[] =>
  Array.from(doc.getElementsByTagNameNS(MODEL_NS, '*')).filter(
    (e) => !isVendor(e)
  );

const find = (doc: Document, id: string) =>
  semantic(doc).find((e) => e.getAttribute('id') === id);

const ancestor = (el: Element, name: string): Element | undefined => {
  let p = el.parentElement;
  while (p && p.localName !== name) {
    p = p.parentElement;
  }

  return p ?? undefined;
};

const diOf = (doc: Document, id: string | undefined, kind: DiKind) =>
  Array.from(doc.getElementsByTagNameNS(BPMNDI_NS, kind)).find(
    (e) => localPart(e.getAttribute('bpmnElement')) === id
  );

const shapeBounds = (doc: Document, id: string | undefined) => {
  const di = diOf(doc, id, 'BPMNShape');

  return di && boundsOf(childrenIn(di, DC_NS, 'Bounds')[0]);
};

const create = (
  doc: Document,
  ns: string,
  local: string,
  attrs: Attrs = {}
) => {
  const root = doc.documentElement;
  let prefix = root.lookupPrefix(ns);
  if (prefix === null && root.lookupNamespaceURI(null) !== ns) {
    prefix = PREFIXES[ns];
    root.setAttributeNS(XMLNS_NS, `xmlns:${prefix}`, ns);
  }
  const el = doc.createElementNS(ns, prefix ? `${prefix}:${local}` : local);
  Object.entries(attrs).forEach(([name, value]) =>
    el.setAttribute(name, String(value))
  );

  return el;
};

export const newId = (doc: Document, kind: string): string => {
  const used = new Set(
    Array.from(doc.querySelectorAll('[id]')).map((e) => e.getAttribute('id'))
  );
  let id: string;
  do {
    id = `${upperFirst(kind)}_${randomSuffix()}`;
  } while (used.has(id));

  return id;
};

const insertAfter = (parent: Element, child: Element, names: string[]) => {
  const last = Array.from(parent.children)
    .filter((c) => names.includes(c.localName))
    .at(-1);
  if (last) {
    last.after(child);
  } else {
    parent.prepend(child);
  }
};

const addRoot = (doc: Document, el: Element) => {
  const root = doc.documentElement;
  root.insertBefore(el, childrenIn(root, BPMNDI_NS, 'BPMNDiagram')[0] ?? null);

  return el;
};

const newProcess = (doc: Document) =>
  addRoot(
    doc,
    create(doc, MODEL_NS, 'process', {
      id: newId(doc, 'process'),
      isExecutable: 'false',
    })
  );

const rootProcess = (doc: Document) =>
  modelChildren(doc.documentElement, 'process')[0] ?? newProcess(doc);

const processOf = (doc: Document, participant: Element) => {
  const ref = localPart(participant.getAttribute('processRef'));
  const existing = ref ? find(doc, ref) : undefined;
  if (existing) {
    return existing;
  }
  const process = newProcess(doc);
  participant.setAttribute('processRef', process.getAttribute('id') ?? '');

  return process;
};

const collaborationOf = (doc: Document) => {
  const root = doc.documentElement;
  const existing = modelChildren(root, 'collaboration')[0];
  if (existing) {
    return existing;
  }
  const collaboration = create(doc, MODEL_NS, 'collaboration', {
    id: newId(doc, 'collaboration'),
  });
  root.insertBefore(
    collaboration,
    modelChildren(root, 'process')[0] ??
      childrenIn(root, BPMNDI_NS, 'BPMNDiagram')[0] ??
      null
  );
  doc
    .getElementsByTagNameNS(BPMNDI_NS, 'BPMNPlane')[0]
    ?.setAttribute('bpmnElement', collaboration.getAttribute('id') ?? '');

  return collaboration;
};

const planeOf = (doc: Document) => {
  const existing = doc.getElementsByTagNameNS(BPMNDI_NS, 'BPMNPlane')[0];
  if (existing) {
    return existing;
  }
  const root =
    modelChildren(doc.documentElement, 'collaboration')[0] ?? rootProcess(doc);
  const plane = create(doc, BPMNDI_NS, 'BPMNPlane', {
    id: newId(doc, 'plane'),
    bpmnElement: root.getAttribute('id') ?? '',
  });
  const diagram = create(doc, BPMNDI_NS, 'BPMNDiagram', {
    id: newId(doc, 'diagram'),
  });
  diagram.append(plane);
  doc.documentElement.append(diagram);

  return plane;
};

const writeBounds = (di: Element, b: Bounds) => {
  const el =
    childrenIn(di, DC_NS, 'Bounds')[0] ??
    create(di.ownerDocument, DC_NS, 'Bounds');
  (['x', 'y', 'width', 'height'] as const).forEach((k) =>
    el.setAttribute(k, String(b[k]))
  );
  if (!el.parentElement) {
    di.prepend(el);
  }
};

const shiftLabel = (di: Element, dx: number, dy: number) => {
  const label = childrenIn(di, BPMNDI_NS, 'BPMNLabel')[0];
  const b = label && boundsOf(childrenIn(label, DC_NS, 'Bounds')[0]);
  if (label && b) {
    writeBounds(label, { ...b, x: b.x + dx, y: b.y + dy });
  }
};

const writeWaypoint = (w: Element, x: number, y: number) => {
  w.setAttribute('x', String(x));
  w.setAttribute('y', String(y));
};

const writeWaypoints = (di: Element, points: Point[]) => {
  childrenIn(di, DI_NS, 'waypoint').forEach((w) => w.remove());
  di.prepend(
    ...points.map(({ x, y }) =>
      create(di.ownerDocument, DI_NS, 'waypoint', { x, y })
    )
  );
};

const addShapeDi = (
  doc: Document,
  id: string,
  b: Bounds,
  attrs: Attrs = {}
) => {
  const shape = create(doc, BPMNDI_NS, 'BPMNShape', {
    id: `${id}_di`,
    bpmnElement: id,
    ...attrs,
  });
  writeBounds(shape, b);
  planeOf(doc).append(shape);
};

const addEdgeDi = (doc: Document, id: string, points: Point[]) => {
  const edge = create(doc, BPMNDI_NS, 'BPMNEdge', {
    id: `${id}_di`,
    bpmnElement: id,
  });
  writeWaypoints(edge, points);
  planeOf(doc).append(edge);
};

const centerOf = (b: Bounds): Point => ({
  x: b.x + b.width / 2,
  y: b.y + b.height / 2,
});
const transpose = (b: Bounds): Bounds => ({
  x: b.y,
  y: b.x,
  width: b.height,
  height: b.width,
});
const swap = (p: Point): Point => ({ x: p.y, y: p.x });

/** An elbow route between the facing sides of two shapes. */
export const route = (a: Bounds, b: Bounds): Point[] => {
  const ac = centerOf(a);
  const bc = centerOf(b);
  if (Math.abs(bc.x - ac.x) < Math.abs(bc.y - ac.y)) {
    return route(transpose(a), transpose(b)).map(swap);
  }
  const forward = bc.x >= ac.x;
  const from = forward ? a.x + a.width : a.x;
  const to = forward ? b.x : b.x + b.width;
  const mid = (from + to) / 2;

  return ac.y === bc.y
    ? [
        { x: from, y: ac.y },
        { x: to, y: bc.y },
      ]
    : [
        { x: from, y: ac.y },
        { x: mid, y: ac.y },
        { x: mid, y: bc.y },
        { x: to, y: bc.y },
      ];
};

const addFlowRef = (parent: Element, name: string, id: string) => {
  const ref = create(parent.ownerDocument, MODEL_NS, name);
  ref.textContent = id;
  insertAfter(
    parent,
    ref,
    name === 'flowNodeRef' ? [...HEADER_CHILDREN, name] : FLOW_REFS
  );
};

const laneSetOf = (doc: Document, container: Element) => {
  const isLane = container.localName === 'lane';
  const name = isLane ? 'childLaneSet' : 'laneSet';
  const owner = isLane ? container : processOf(doc, container);
  const existing = modelChildren(owner, name)[0];
  if (existing) {
    return existing;
  }
  const set = create(doc, MODEL_NS, name, { id: newId(doc, name) });
  insertAfter(
    owner,
    set,
    isLane ? [...HEADER_CHILDREN, 'flowNodeRef'] : HEADER_CHILDREN
  );

  return set;
};

const scopeOf = (doc: Document, containerId?: string) => {
  const container = containerId ? find(doc, containerId) : undefined;
  if (container && SUB_PROCESSES.has(container.localName)) {
    return { parent: container };
  }
  if (container?.localName === 'participant') {
    return { parent: processOf(doc, container) };
  }
  if (container?.localName === 'lane') {
    return {
      parent: ancestor(container, 'process') ?? rootProcess(doc),
      lane: container,
    };
  }

  return { parent: rootProcess(doc) };
};

const insertSemantic = (
  doc: Document,
  kind: AddKind,
  id: string,
  containerId?: string
): boolean => {
  if (kind === 'participant') {
    const process = newProcess(doc);
    insertAfter(
      collaborationOf(doc),
      create(doc, MODEL_NS, 'participant', {
        id,
        processRef: process.getAttribute('id') ?? '',
      }),
      [...HEADER_CHILDREN, 'participant']
    );

    return true;
  }
  if (kind === 'lane') {
    const container = containerId ? find(doc, containerId) : undefined;
    if (
      container?.localName !== 'participant' &&
      container?.localName !== 'lane'
    ) {
      return false;
    }
    laneSetOf(doc, container).append(create(doc, MODEL_NS, 'lane', { id }));

    return true;
  }
  const { parent, lane } = scopeOf(doc, containerId);
  const el = create(doc, MODEL_NS, kind, { id });
  if (kind === 'textAnnotation') {
    el.append(create(doc, MODEL_NS, 'text'));
  }
  parent.append(el);
  if (lane && FLOW_NODE_KINDS.has(kind)) {
    addFlowRef(lane, 'flowNodeRef', id);
  }

  return true;
};

/** Adds an element centered on `at`, inside `containerId` when given; undefined when it cannot go there. */
export const addElement = (
  doc: Document,
  args: { kind: AddKind; at: Point; containerId?: string }
): string | undefined => {
  const { kind, at, containerId } = args;
  const [width, height] = ADD_KIND_SIZES[kind];
  const id = newId(doc, kind);
  if (!insertSemantic(doc, kind, id, containerId)) {
    return undefined;
  }
  const isPool = kind === 'participant' || kind === 'lane';
  addShapeDi(
    doc,
    id,
    { x: at.x - width / 2, y: at.y - height / 2, width, height },
    isPool ? { isHorizontal: 'true' } : {}
  );

  return id;
};

const endsOf = (el: Element): [string, string] | undefined => {
  const attr = (name: string) => localPart(el.getAttribute(name));
  const child = (name: string) =>
    localPart(modelChildren(el, name)[0]?.textContent);
  const owner = localPart(el.parentElement?.getAttribute('id'));
  const ends: Record<string, [string?, string?]> = {
    dataInputAssociation: [child('sourceRef'), owner],
    dataOutputAssociation: [owner, child('targetRef')],
  };
  const [source, target] = ends[el.localName] ?? [
    attr('sourceRef'),
    attr('targetRef'),
  ];

  return source && target ? [source, target] : undefined;
};

const poolOf = (el: Element) =>
  el.localName === 'participant'
    ? localPart(el.getAttribute('processRef')) ?? el.getAttribute('id')
    : ancestor(el, 'process')?.getAttribute('id');

interface Connection {
  kind: string;
  host?: Element | null;
  from: Element;
  to: Element;
}

type Rule = (doc: Document, s: Element, t: Element) => Connection | undefined;

const isNode = (e: Element) => FLOW_NODE_KINDS.has(e.localName);
const isPoolEnd = (e: Element) => isNode(e) || e.localName === 'participant';
const isAnnotatable = (e: Element) =>
  isNode(e) || DATA_REFERENCES.has(e.localName);

const isFlowSource = (e: Element) => isNode(e) && e.localName !== 'endEvent';
const isFlowTarget = (e: Element) =>
  isNode(e) && !NOT_FLOW_TARGETS.has(e.localName);
const inDifferentPools = (a: Element, b: Element) => {
  const [poolA, poolB] = [poolOf(a), poolOf(b)];

  return (
    isPoolEnd(a) && isPoolEnd(b) && Boolean(poolA && poolB) && poolA !== poolB
  );
};

const sequenceFlow: Rule = (_, from, to) =>
  isFlowSource(from) &&
  isFlowTarget(to) &&
  from.parentElement === to.parentElement
    ? { kind: 'sequenceFlow', host: from.parentElement, from, to }
    : undefined;

const messageFlow: Rule = (doc, from, to) =>
  inDifferentPools(from, to)
    ? {
        kind: 'messageFlow',
        host: modelChildren(doc.documentElement, 'collaboration')[0],
        from,
        to,
      }
    : undefined;

const association: Rule = (_, s, t) => {
  const [note, other] = s.localName === 'textAnnotation' ? [s, t] : [t, s];

  return note.localName === 'textAnnotation' && isAnnotatable(other)
    ? { kind: 'association', host: note.parentElement, from: other, to: note }
    : undefined;
};

const dataAssociation: Rule = (_, from, to) => {
  if (ACTIVITY_KINDS.has(from.localName) && DATA_REFERENCES.has(to.localName)) {
    return { kind: 'dataOutputAssociation', host: from, from, to };
  }

  return DATA_REFERENCES.has(from.localName) && ACTIVITY_KINDS.has(to.localName)
    ? { kind: 'dataInputAssociation', host: to, from, to }
    : undefined;
};

const RULES: Rule[] = [sequenceFlow, messageFlow, association, dataAssociation];

const writeLink = (
  { kind, host, from, to }: Required<Connection>,
  el: Element
) => {
  const fromId = from.getAttribute('id') ?? '';
  const toId = to.getAttribute('id') ?? '';
  if (!kind.startsWith('data')) {
    el.setAttribute('sourceRef', fromId);
    el.setAttribute('targetRef', toId);
    host?.append(el);

    return;
  }
  const isInput = kind === 'dataInputAssociation';
  const ref = create(
    el.ownerDocument,
    MODEL_NS,
    isInput ? 'sourceRef' : 'targetRef'
  );
  ref.textContent = isInput ? fromId : toId;
  el.append(ref);
  insertAfter(host as Element, el, [
    ...FLOW_REFS,
    'ioSpecification',
    'property',
    'dataInputAssociation',
    ...(isInput ? [] : ['dataOutputAssociation']),
  ]);
};

/** Connects two elements with the flow or association their kinds call for; undefined when none fits. */
export const connect = (
  doc: Document,
  args: { sourceId: string; targetId: string }
): string | undefined => {
  const s = find(doc, args.sourceId);
  const t = find(doc, args.targetId);
  const link =
    s && t && s !== t
      ? RULES.map((rule) => rule(doc, s, t)).find(Boolean)
      : undefined;
  if (!link?.host) {
    return undefined;
  }
  const id = newId(doc, link.kind);
  writeLink(
    link as Required<Connection>,
    create(doc, MODEL_NS, link.kind, { id })
  );
  if (link.kind === 'sequenceFlow') {
    addFlowRef(link.from, 'outgoing', id);
    addFlowRef(link.to, 'incoming', id);
  }
  const a = shapeBounds(doc, link.from.getAttribute('id') ?? '');
  const b = shapeBounds(doc, link.to.getAttribute('id') ?? '');
  if (a && b) {
    addEdgeDi(doc, id, route(a, b));
  }

  return id;
};

/** Sets the `name` of an element, or the text of an annotation. */
export const rename = (
  doc: Document,
  args: { id: string; name: string }
): string | undefined => {
  const el = find(doc, args.id);
  if (!el) {
    return undefined;
  }
  if (el.localName === 'textAnnotation') {
    const text = modelChildren(el, 'text')[0] ?? create(doc, MODEL_NS, 'text');
    text.textContent = args.name;
    el.append(text);
  } else if (args.name) {
    el.setAttribute('name', args.name);
  } else {
    el.removeAttribute('name');
  }

  return args.id;
};

const isOpenContainer = (doc: Document, el: Element) =>
  el.localName === 'participant' ||
  el.localName === 'lane' ||
  (SUB_PROCESSES.has(el.localName) &&
    diOf(doc, el.getAttribute('id') ?? '', 'BPMNShape')?.getAttribute(
      'isExpanded'
    ) !== 'false');

const shiftBounds = (di: Element, dx: number, dy: number) => {
  const b = boundsOf(childrenIn(di, DC_NS, 'Bounds')[0]);
  if (b) {
    writeBounds(di, { ...b, x: b.x + dx, y: b.y + dy });
  }
  shiftLabel(di, dx, dy);
};

const relane = (doc: Document, node: Element, to: Bounds) => {
  const process = ancestor(node, 'process');
  const id = node.getAttribute('id');
  const lanes = semantic(doc).filter(
    (e) => e.localName === 'lane' && ancestor(e, 'process') === process
  );
  const target = lanes
    .flatMap((lane) => {
      const b = shapeBounds(doc, lane.getAttribute('id') ?? '');

      return b && containsCenter(b, to) ? [{ lane, b }] : [];
    })
    .sort((x, y) => area(x.b) - area(y.b))[0];
  lanes.forEach((lane) =>
    modelChildren(lane, 'flowNodeRef')
      .filter((ref) => localPart(ref.textContent) === id)
      .forEach((ref) => ref.remove())
  );
  if (target && id) {
    addFlowRef(target.lane, 'flowNodeRef', id);
  }
};

interface Moved {
  /** shapes whose bounds changed */
  touched: Set<string>;
  /** shapes that moved by the same delta as the dragged one */
  translated: Set<string>;
}

const isInside = (b: Bounds, outer: Bounds) =>
  area(b) < area(outer) && containsCenter(outer, b);

const carryChildren = (
  doc: Document,
  id: string,
  old: Bounds,
  delta: Point,
  moved: Moved
) =>
  Array.from(doc.getElementsByTagNameNS(BPMNDI_NS, 'BPMNShape')).forEach(
    (shape) => {
      const childId = localPart(shape.getAttribute('bpmnElement'));
      const b = boundsOf(childrenIn(shape, DC_NS, 'Bounds')[0]);
      if (childId && childId !== id && b && isInside(b, old)) {
        shiftBounds(shape, delta.x, delta.y);
        moved.touched.add(childId);
        moved.translated.add(childId);
      }
    }
  );

const remap = (b: Bounds, from: Bounds, to: Bounds): Bounds => ({
  ...b,
  x: to.x + ((b.x - from.x) * to.width) / from.width,
  y: to.y + ((b.y - from.y) * to.height) / from.height,
});

const carryBoundaryEvents = (
  doc: Document,
  old: Bounds,
  bounds: Bounds,
  moved: Moved
) => {
  const resized = old.width !== bounds.width || old.height !== bounds.height;
  semantic(doc)
    .filter(
      (e) =>
        e.localName === 'boundaryEvent' &&
        moved.touched.has(localPart(e.getAttribute('attachedToRef')) ?? '')
    )
    .map((e) => e.getAttribute('id') ?? '')
    .filter((eventId) => !moved.touched.has(eventId))
    .forEach((eventId) => {
      const di = diOf(doc, eventId, 'BPMNShape');
      const b = shapeBounds(doc, eventId);
      if (!di || !b) {
        return;
      }
      if (resized) {
        writeBounds(di, remap(b, old, bounds));
      } else {
        shiftBounds(di, bounds.x - old.x, bounds.y - old.y);
        moved.translated.add(eventId);
      }
      moved.touched.add(eventId);
    });
};

const shiftEdge = (edgeDi: Element, { x, y }: Point) => {
  childrenIn(edgeDi, DI_NS, 'waypoint').forEach((w) =>
    writeWaypoint(
      w,
      Number(w.getAttribute('x')) + x,
      Number(w.getAttribute('y')) + y
    )
  );
  shiftLabel(edgeDi, x, y);
};

const rerouteEdge = (doc: Document, edgeDi: Element, [from, to]: string[]) => {
  const a = shapeBounds(doc, from);
  const b = shapeBounds(doc, to);
  if (a && b) {
    childrenIn(edgeDi, BPMNDI_NS, 'BPMNLabel').forEach((l) => l.remove());
    writeWaypoints(edgeDi, route(a, b));
  }
};

const fixEdges = (doc: Document, delta: Point, moved: Moved) =>
  Array.from(doc.getElementsByTagNameNS(BPMNDI_NS, 'BPMNEdge')).forEach(
    (edgeDi) => {
      const edge = find(
        doc,
        localPart(edgeDi.getAttribute('bpmnElement')) ?? ''
      );
      const ends = edge && endsOf(edge);
      if (!ends) {
        return;
      }
      if (ends.every((end) => moved.translated.has(end))) {
        shiftEdge(edgeDi, delta);
      } else if (ends.some((end) => moved.touched.has(end))) {
        rerouteEdge(doc, edgeDi, ends);
      }
    }
  );

/**
 * Sets the absolute bounds of a shape. A pure move carries the shapes inside a
 * container and the boundary events along; a resize keeps boundary events at
 * their relative place. Edges that end on a changed shape are re-routed, or
 * shifted when both of their ends moved together.
 */
export const moveShape = (
  doc: Document,
  args: ShapeMove
): string | undefined => {
  const { id, bounds } = args;
  const di = diOf(doc, id, 'BPMNShape');
  const old = shapeBounds(doc, id);
  const el = find(doc, id);
  if (!di || !old || !el) {
    return undefined;
  }
  const delta = { x: bounds.x - old.x, y: bounds.y - old.y };
  const resized = old.width !== bounds.width || old.height !== bounds.height;
  const moved: Moved = {
    touched: new Set([id]),
    translated: new Set(resized ? [] : [id]),
  };
  writeBounds(di, bounds);
  shiftLabel(di, delta.x, delta.y);
  if (!resized && isOpenContainer(doc, el)) {
    carryChildren(doc, id, old, delta, moved);
  }
  carryBoundaryEvents(doc, old, bounds, moved);
  fixEdges(doc, delta, moved);
  if (!resized && FLOW_NODE_KINDS.has(el.localName)) {
    relane(doc, el, bounds);
  }

  return id;
};

const idsOf = (doomed: Set<Element>) =>
  new Set(
    [...doomed]
      .flatMap((e) => [e, ...Array.from(e.querySelectorAll('[id]'))])
      .filter((e) => !isVendor(e))
      .map((e) => e.getAttribute('id'))
  );

/** Deletes an element with every flow, association, boundary event, reference and diagram shape that points at it. */
export const deleteElement = (
  doc: Document,
  args: { id: string }
): string | undefined => {
  const target = find(doc, args.id);
  if (!target) {
    return undefined;
  }
  const doomed = new Set([target]);
  const processRef = localPart(target.getAttribute('processRef'));
  const process =
    target.localName === 'participant' && processRef
      ? find(doc, processRef)
      : undefined;
  if (process) {
    doomed.add(process);
  }
  const all = semantic(doc);
  for (let size = 0; size !== doomed.size; ) {
    size = doomed.size;
    const ids = idsOf(doomed);
    all
      .filter((e) => !doomed.has(e))
      .filter((e) => {
        const ends = LINK_ELEMENTS.has(e.localName) ? endsOf(e) : undefined;
        const host = localPart(e.getAttribute('attachedToRef'));

        return Boolean(
          ends?.some((end) => ids.has(end)) || (host && ids.has(host))
        );
      })
      .forEach((e) => doomed.add(e));
  }
  const ids = idsOf(doomed);
  (['BPMNShape', 'BPMNEdge'] as const).forEach((kind) =>
    Array.from(doc.getElementsByTagNameNS(BPMNDI_NS, kind))
      .filter((di) => ids.has(localPart(di.getAttribute('bpmnElement')) ?? ''))
      .forEach((di) => di.remove())
  );
  all
    .filter((e) => !doomed.has(e))
    .forEach((e) => {
      if (
        ['flowNodeRef', 'incoming', 'outgoing'].includes(e.localName) &&
        ids.has(localPart(e.textContent) ?? '')
      ) {
        e.remove();
      }
      if (ids.has(localPart(e.getAttribute('default')) ?? '')) {
        e.removeAttribute('default');
      }
    });
  doomed.forEach((e) => e.remove());
  semantic(doc)
    .filter(
      (e) =>
        ['laneSet', 'childLaneSet'].includes(e.localName) &&
        modelChildren(e, 'lane').length === 0
    )
    .forEach((e) => e.remove());

  return args.id;
};

/** Runs `edit` on a parsed copy of `xml` and serializes it back, keeping the XML declaration. */
export const editXml = <T>(
  xml: string,
  edit: (doc: XMLDocument) => T
): { xml: string; result: T } => {
  const doc = new DOMParser().parseFromString(xml, 'application/xml');
  const result = edit(doc);
  const declaration = /^\s*<\?xml[^>]*\?>/.exec(xml)?.[0].trim();
  const body = new XMLSerializer().serializeToString(doc);

  return { xml: declaration ? `${declaration}\n${body}` : body, result };
};

export const blankDiagramXml = (): string => {
  const [definitions, process, diagram, plane] = Array.from(
    { length: 4 },
    randomSuffix
  );

  return `<?xml version="1.0" encoding="UTF-8"?>
<bpmn:definitions xmlns:bpmn="${MODEL_NS}" xmlns:bpmndi="${BPMNDI_NS}" xmlns:dc="${DC_NS}" xmlns:di="${DI_NS}" id="Definitions_${definitions}" targetNamespace="urn:openmetadata:business-process">
  <bpmn:process id="Process_${process}" isExecutable="false"/>
  <bpmndi:BPMNDiagram id="Diagram_${diagram}">
    <bpmndi:BPMNPlane id="Plane_${plane}" bpmnElement="Process_${process}"/>
  </bpmndi:BPMNDiagram>
</bpmn:definitions>`;
};
