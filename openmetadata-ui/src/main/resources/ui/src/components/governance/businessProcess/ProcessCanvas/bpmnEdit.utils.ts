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

import { isEqual, upperFirst } from 'lodash';
import {
  declareUtf8,
  XML_DECLARATION,
} from '../../../../utils/BpmnDocumentUtils';
import {
  Bounds,
  BpmnDiagram,
  Point,
  ShapeInfo,
  ShapeMove,
  SUB_PROCESS_KINDS,
} from './bpmn.types';
import {
  ACTIVITY_KINDS,
  AddKind,
  ADD_KIND_SIZES,
  CATCH_EVENT_DEFINITIONS,
  ConnectionRefusal,
  FLOW_NODE_KINDS,
  HEADER_CHILDREN,
  LINK_ELEMENTS,
  MIN_LANE_HEIGHT,
  MIN_LANE_WIDTH,
  OM_NS,
  Routing,
  TIMER_DEFAULT_DURATION,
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
  parseBpmnXml,
} from './bpmnParse.utils';

const XMLNS_NS = 'http://www.w3.org/2000/xmlns/';
const PREFIXES: Record<string, string> = {
  [OM_NS]: 'om',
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

export const find = (doc: Document, id: string) =>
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

export const create = (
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

export const insertAfter = (
  parent: Element,
  child: Element,
  names: string[]
) => {
  const last = Array.from(parent.children)
    .filter((c) => names.includes(c.localName))
    .at(-1);
  if (last) {
    last.after(child);
  } else {
    parent.prepend(child);
  }
};

export const addRoot = (doc: Document, el: Element) => {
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

/** Writes a diagram the parser laid out into a document that has no BPMNDI. */
export const writeGeneratedDiagram = (
  doc: Document,
  diagram: BpmnDiagram,
  shapes: ReadonlyMap<string, ShapeInfo>
) => {
  diagram.shapes.forEach(({ elementId, bounds, isExpanded }) => {
    const kind = shapes.get(elementId)?.kind;
    addShapeDi(doc, elementId, bounds, {
      ...(kind === 'lane' || kind === 'participant'
        ? { isHorizontal: 'true' }
        : {}),
      ...(isExpanded ? { isExpanded: 'true' } : {}),
      ...(kind === 'exclusiveGateway' ? { isMarkerVisible: 'true' } : {}),
    });
  });
  diagram.edges.forEach(({ elementId, points }) =>
    addEdgeDi(doc, elementId, [...points])
  );
};

/**
 * Gives a document that has no BPMNDI the layout the canvas shows for it, so an edit that writes
 * diagram information for one element does not leave the rest to a layout that is generated again.
 */
const ensureDiagram = (doc: Document) => {
  if (doc.getElementsByTagNameNS(BPMNDI_NS, 'BPMNShape').length > 0) {
    return;
  }
  const parsed = parseBpmnXml(new XMLSerializer().serializeToString(doc));
  const [diagram] = parsed.ok ? parsed.model.diagrams : [];
  if (parsed.ok && parsed.model.generatedLayout && diagram) {
    writeGeneratedDiagram(doc, diagram, parsed.model.shapes);
  }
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

interface RouteOptions {
  style?: Routing;
  /** a gateway leaves from its top or bottom vertex towards another row */
  fromGateway?: boolean;
}

const clipToEdge = (b: Bounds, from: Point, to: Point): Point => {
  const dx = to.x - from.x;
  const dy = to.y - from.y;
  if (!dx && !dy) {
    return from;
  }
  const t = Math.min(
    dx ? b.width / 2 / Math.abs(dx) : Infinity,
    dy ? b.height / 2 / Math.abs(dy) : Infinity
  );

  return { x: Math.round(from.x + dx * t), y: Math.round(from.y + dy * t) };
};

/** An elbow route between the facing sides of two shapes, or a line between their borders. */
export const route = (
  a: Bounds,
  b: Bounds,
  { style, fromGateway }: RouteOptions = {}
): Point[] => {
  const ac = centerOf(a);
  const bc = centerOf(b);
  if (style === 'straight') {
    return [clipToEdge(a, ac, bc), clipToEdge(b, bc, ac)];
  }
  if (fromGateway && Math.abs(bc.y - ac.y) > a.height / 2 && b.x > ac.x) {
    const top = bc.y < ac.y;

    return [
      { x: ac.x, y: top ? a.y : a.y + a.height },
      { x: ac.x, y: bc.y },
      { x: b.x, y: bc.y },
    ];
  }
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

/** Gives every flow node the innermost lane its center is in. */
const syncLaneRefs = (doc: Document) =>
  semantic(doc)
    .filter((e) => FLOW_NODE_KINDS.has(e.localName))
    .forEach((node) => {
      const to = shapeBounds(doc, node.getAttribute('id') ?? '');
      if (to) {
        relane(doc, node, to);
      }
    });

const ownerProcess = (doc: Document, container?: Element) =>
  container ? processOf(doc, container) : rootProcess(doc);

const laneSetOf = (doc: Document, container?: Element) => {
  const isLane = container?.localName === 'lane';
  const name = isLane ? 'childLaneSet' : 'laneSet';
  const owner = container && isLane ? container : ownerProcess(doc, container);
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

export const elementOf = (kind: AddKind): string =>
  kind in CATCH_EVENT_DEFINITIONS ? 'intermediateCatchEvent' : kind;

export const addEventDefinition = (el: Element, kind: AddKind) => {
  const definition =
    CATCH_EVENT_DEFINITIONS[kind as keyof typeof CATCH_EVENT_DEFINITIONS];
  if (!definition) {
    return;
  }
  const doc = el.ownerDocument;
  const child = create(doc, MODEL_NS, definition);
  if (definition === 'timerEventDefinition') {
    const duration = create(doc, MODEL_NS, 'timeDuration');
    duration.textContent = TIMER_DEFAULT_DURATION;
    child.append(duration);
  }
  el.append(child);
};

interface NewElement {
  kind: AddKind;
  id: string;
  name?: string;
  containerId?: string;
}

const insertParticipant = (doc: Document, { id, name }: NewElement) => {
  const process = newProcess(doc);
  insertAfter(
    collaborationOf(doc),
    create(doc, MODEL_NS, 'participant', {
      id,
      ...(name ? { name } : {}),
      processRef: process.getAttribute('id') ?? '',
    }),
    [...HEADER_CHILDREN, 'participant']
  );

  return true;
};

const insertLane = (doc: Document, { id, name, containerId }: NewElement) => {
  const container = containerId ? find(doc, containerId) : undefined;
  const isPool =
    container?.localName === 'participant' || container?.localName === 'lane';
  const isLoose =
    !container && !modelChildren(doc.documentElement, 'collaboration')[0];
  if (!isPool && !isLoose) {
    return false;
  }
  laneSetOf(doc, container).append(
    create(doc, MODEL_NS, 'lane', { id, ...(name ? { name } : {}) })
  );

  return true;
};

const insertFlowElement = (
  doc: Document,
  { kind, id, name, containerId }: NewElement
) => {
  const { parent, lane } = scopeOf(doc, containerId);
  const element = elementOf(kind);
  const named: Attrs = name ? { name } : {};
  const el = create(doc, MODEL_NS, element, {
    id,
    ...(kind === 'textAnnotation' ? {} : named),
  });
  if (kind === 'textAnnotation') {
    const text = create(doc, MODEL_NS, 'text');
    text.textContent = name ?? '';
    el.append(text);
  }
  addEventDefinition(el, kind);
  parent.append(el);
  if (lane && FLOW_NODE_KINDS.has(element)) {
    addFlowRef(lane, 'flowNodeRef', id);
  }

  return true;
};

const insertSemantic = (doc: Document, element: NewElement): boolean => {
  if (element.kind === 'participant') {
    return insertParticipant(doc, element);
  }

  return element.kind === 'lane'
    ? insertLane(doc, element)
    : insertFlowElement(doc, element);
};

export const SHAPE_ATTRS: Partial<Record<AddKind, Attrs>> = {
  participant: { isHorizontal: 'true' },
  lane: { isHorizontal: 'true' },
  subProcess: { isExpanded: 'false' },
  exclusiveGateway: { isMarkerVisible: 'true' },
};

/** Adds an element centered on `at`, inside `containerId` when given; undefined when it cannot go there. */
export const addElement = (
  doc: Document,
  args: { kind: AddKind; at: Point; containerId?: string; name?: string }
): string | undefined => {
  const { kind, at, containerId, name } = args;
  ensureDiagram(doc);
  const [width, height] = ADD_KIND_SIZES[kind];
  const id = newId(doc, elementOf(kind));
  if (!insertSemantic(doc, { kind, id, name, containerId })) {
    return undefined;
  }
  addShapeDi(
    doc,
    id,
    { x: at.x - width / 2, y: at.y - height / 2, width, height },
    SHAPE_ATTRS[kind]
  );
  if (kind === 'lane') {
    syncLaneRefs(doc);
  }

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

const isGateway = (el: Element | undefined) =>
  Boolean(el?.localName.endsWith('Gateway'));

const routeBetween = (
  doc: Document,
  [from, to]: [Element | undefined, Element | undefined],
  routing?: Routing
): Point[] | undefined => {
  const a = shapeBounds(doc, from?.getAttribute('id') ?? '');
  const b = shapeBounds(doc, to?.getAttribute('id') ?? '');

  return a && b
    ? route(a, b, { style: routing, fromGateway: isGateway(from) })
    : undefined;
};

/** Why a flow from `sourceId` to `targetId` is not allowed, or undefined when it is. */
export const connectionRefusal = (
  doc: Document,
  args: { sourceId: string; targetId: string }
): ConnectionRefusal | undefined => {
  const s = find(doc, args.sourceId);
  const t = find(doc, args.targetId);
  if (s && s === t) {
    return 'selfLoop';
  }
  if (!s || !t || !isNode(s) || !isNode(t)) {
    return 'unsupported';
  }
  if (s.localName === 'endEvent') {
    return 'outOfEnd';
  }
  if (t.localName === 'startEvent') {
    return 'intoStart';
  }
  const isLinked = semantic(doc).some(
    (e) =>
      e.localName === 'sequenceFlow' &&
      e.getAttribute('sourceRef') === args.sourceId &&
      e.getAttribute('targetRef') === args.targetId
  );

  return isLinked ? 'duplicate' : undefined;
};

/** Connects two elements with the flow or association their kinds call for; undefined when none fits. */
export const connect = (
  doc: Document,
  args: { sourceId: string; targetId: string },
  routing?: Routing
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
  const points = routeBetween(doc, [link.from, link.to], routing);
  if (points) {
    addEdgeDi(doc, id, points);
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

const rerouteEdge = (
  doc: Document,
  edgeDi: Element,
  ends: string[],
  routing?: Routing
) => {
  const points = routeBetween(
    doc,
    [find(doc, ends[0]), find(doc, ends[1])],
    routing
  );
  if (points) {
    childrenIn(edgeDi, BPMNDI_NS, 'BPMNLabel').forEach((l) => l.remove());
    writeWaypoints(edgeDi, points);
  }
};

const fixEdges = (
  doc: Document,
  delta: Point,
  moved: Moved,
  routing?: Routing
) => {
  // reversed so that, like find, the first element with an id wins
  const byId = new Map(
    semantic(doc)
      .reverse()
      .map((e) => [e.getAttribute('id'), e])
  );
  Array.from(doc.getElementsByTagNameNS(BPMNDI_NS, 'BPMNEdge')).forEach(
    (edgeDi) => {
      const edge = byId.get(
        localPart(edgeDi.getAttribute('bpmnElement')) ?? ''
      );
      const ends = edge && endsOf(edge);
      if (!ends) {
        return;
      }
      if (ends.every((end) => moved.translated.has(end))) {
        shiftEdge(edgeDi, delta);
      } else if (ends.some((end) => moved.touched.has(end))) {
        rerouteEdge(doc, edgeDi, ends, routing);
      }
    }
  );
};

/**
 * Sets the absolute bounds of a shape. A pure move carries the shapes inside a
 * container and the boundary events along; a resize keeps boundary events at
 * their relative place. Edges that end on a changed shape are re-routed, or
 * shifted when both of their ends moved together.
 */
const clampedBounds = (el: Element, old: Bounds, next: Bounds): Bounds => {
  const isResize = old.width !== next.width || old.height !== next.height;

  return el.localName === 'lane' && isResize
    ? {
        ...next,
        width: Math.max(next.width, MIN_LANE_WIDTH),
        height: Math.max(next.height, MIN_LANE_HEIGHT),
      }
    : next;
};

const carryContents = (
  doc: Document,
  el: Element,
  { old, delta, moved }: { old: Bounds; delta: Point; moved: Moved }
) => {
  if (isOpenContainer(doc, el)) {
    carryChildren(doc, el.getAttribute('id') ?? '', old, delta, moved);
  }
};

const relaneMoved = (doc: Document, el: Element, bounds: Bounds) => {
  if (FLOW_NODE_KINDS.has(el.localName)) {
    relane(doc, el, bounds);
  }
};

export const moveShape = (
  doc: Document,
  args: ShapeMove,
  routing?: Routing
): string | undefined => {
  const { id } = args;
  ensureDiagram(doc);
  const di = diOf(doc, id, 'BPMNShape');
  const old = shapeBounds(doc, id);
  const el = find(doc, id);
  if (!di || !old || !el) {
    return undefined;
  }
  const bounds = clampedBounds(el, old, args.bounds);
  // React Flow ends every press on a resize handle with a resize, also one that moved nothing
  if (isEqual(bounds, old)) {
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
  if (!resized) {
    carryContents(doc, el, { old, delta, moved });
  }
  carryBoundaryEvents(doc, old, bounds, moved);
  fixEdges(doc, delta, moved, routing);
  if (!resized) {
    relaneMoved(doc, el, bounds);
  }
  if (el.localName === 'lane') {
    syncLaneRefs(doc);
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

const APPEND_GAP = 70;
const APPEND_MARGIN = 10;
const APPEND_ROW = 120;
const APPEND_TRIES = 8;

const overlaps = (a: Bounds, b: Bounds) =>
  a.x < b.x + b.width + APPEND_MARGIN &&
  a.x + a.width + APPEND_MARGIN > b.x &&
  a.y < b.y + b.height + APPEND_MARGIN &&
  a.y + a.height + APPEND_MARGIN > b.y;

const containerOf = (doc: Document, source: Element): string | undefined => {
  const parent = source.parentElement;
  if (parent && SUB_PROCESSES.has(parent.localName)) {
    return parent.getAttribute('id') ?? undefined;
  }
  const processId = parent?.getAttribute('id');

  return (
    modelChildren(doc.documentElement, 'collaboration')
      .flatMap((c) => modelChildren(c, 'participant'))
      .find((p) => localPart(p.getAttribute('processRef')) === processId)
      ?.getAttribute('id') ?? undefined
  );
};

/**
 * Adds an element to the right of `sourceId`, a row lower for as long as that
 * spot is taken, and connects the two; returns the new element's id.
 */
export const appendElement = (
  doc: Document,
  args: { sourceId: string; kind: AddKind; name?: string },
  routing?: Routing
): string | undefined => {
  const { sourceId, kind, name } = args;
  ensureDiagram(doc);
  const source = find(doc, sourceId);
  const from = shapeBounds(doc, sourceId);
  if (!source || !from || !isFlowSource(source)) {
    return undefined;
  }
  const [width, height] = ADD_KIND_SIZES[kind];
  const occupied = semantic(doc)
    .filter((e) => !isOpenContainer(doc, e))
    .flatMap((e) => shapeBounds(doc, e.getAttribute('id') ?? '') ?? []);
  const x = from.x + from.width + APPEND_GAP;
  let y = from.y + from.height / 2 - height / 2;
  for (
    let i = 0;
    i < APPEND_TRIES &&
    occupied.some((b) => overlaps({ x, y, width, height }, b));
    i++
  ) {
    y += APPEND_ROW;
  }
  const id = addElement(doc, {
    kind,
    name,
    at: { x: x + width / 2, y: y + height / 2 },
    containerId: containerOf(doc, source),
  });
  const added = id ? find(doc, id) : undefined;
  if (!id || !added) {
    return undefined;
  }
  relane(doc, added, { x, y, width, height });

  return connect(doc, { sourceId, targetId: id }, routing) && id;
};

/** The parser's message when `xml` is not well-formed, so a caller can refuse it before editing. */
export const xmlParseError = (xml: string): string | undefined => {
  const doc = new DOMParser().parseFromString(xml, 'application/xml');
  const error = doc.getElementsByTagName('parsererror')[0];

  return error ? (error.textContent ?? '').trim().slice(0, 300) : undefined;
};

/** Runs `edit` on a parsed copy of `xml` and serializes it back, declared as UTF-8 as it is sent. */
export const editXml = <T>(
  xml: string,
  edit: (doc: XMLDocument) => T
): { xml: string; result: T } => {
  const doc = new DOMParser().parseFromString(xml, 'application/xml');
  const result = edit(doc);
  const declaration = XML_DECLARATION.exec(xml)?.[0].trim();
  // Chromium and WebKit serialize the parsed document's own declaration, with its original encoding.
  const body = new XMLSerializer()
    .serializeToString(doc)
    .replace(XML_DECLARATION, '');

  return {
    xml: declaration ? `${declareUtf8(declaration)}\n${body}` : body,
    result,
  };
};

/** Moves a shape by `dx`, `dy`; a lane takes the elements inside it along. */
export const nudgeShape = (
  doc: Document,
  args: { id: string; dx: number; dy: number },
  routing?: Routing
): string | undefined => {
  ensureDiagram(doc);
  const b = shapeBounds(doc, args.id);

  return b
    ? moveShape(
        doc,
        { id: args.id, bounds: { ...b, x: b.x + args.dx, y: b.y + args.dy } },
        routing
      )
    : undefined;
};

/** Redraws every flow between its two shapes in the given routing. */
export const rerouteAll = (doc: Document, routing: Routing): boolean => {
  let changed = false;
  Array.from(doc.getElementsByTagNameNS(BPMNDI_NS, 'BPMNEdge')).forEach(
    (edgeDi) => {
      const edge = find(
        doc,
        localPart(edgeDi.getAttribute('bpmnElement')) ?? ''
      );
      const ends = edge && endsOf(edge);
      const points =
        ends &&
        routeBetween(doc, [find(doc, ends[0]), find(doc, ends[1])], routing);
      if (points) {
        writeWaypoints(edgeDi, points);
        changed = true;
      }
    }
  );

  return changed;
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
