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

import {
  ActivityInfo,
  Bounds,
  BpmnDiagram,
  BpmnParseResult,
  BpmnWarning,
  DiEdge,
  DiShape,
  EdgeInfo,
  EventDefinitionKind,
  EventInfo,
  EVENT_DEFINITIONS,
  EVENT_KINDS,
  LoopKind,
  Point,
  ShapeInfo,
  ShapeKind,
  SHAPE_KINDS,
  SUB_PROCESS_KINDS,
} from './bpmn.types';
import { ACTIVITY_KINDS } from './bpmnEdit.constants';
import { layoutModel, unionBounds } from './bpmnLayout.utils';

/* eslint-disable sonarjs/no-clear-text-protocols -- XML namespace identifiers, never fetched */
export const MODEL_NS = 'http://www.omg.org/spec/BPMN/20100524/MODEL';
export const BPMNDI_NS = 'http://www.omg.org/spec/BPMN/20100524/DI';
export const DC_NS = 'http://www.omg.org/spec/DD/20100524/DC';
export const DI_NS = 'http://www.omg.org/spec/DD/20100524/DI';
/* eslint-enable sonarjs/no-clear-text-protocols */
const DOCUMENTATION_LIMIT = 8000;

type Mutable<T> = { -readonly [K in keyof T]: T[K] };
type ShapeDraft = Omit<Mutable<ShapeInfo>, 'laneIds'> & { laneIds: string[] };

const SHAPE_KIND_SET: ReadonlySet<string> = new Set(SHAPE_KINDS);
const EVENT_DEFINITION_SET: ReadonlySet<string> = new Set(EVENT_DEFINITIONS);

export const localPart = (
  qname: string | null | undefined
): string | undefined => {
  const value = qname?.trim();

  return value ? value.slice(value.indexOf(':') + 1) : undefined;
};

export const childrenIn = (el: Element, ns: string, name?: string): Element[] =>
  Array.from(el.children).filter(
    (c) => c.namespaceURI === ns && (name === undefined || c.localName === name)
  );

export const modelChildren = (el: Element, name?: string) =>
  childrenIn(el, MODEL_NS, name);

const childText = (
  el: Element,
  name: string,
  verbatim = false
): string | undefined => {
  const text = modelChildren(el, name)[0]?.textContent;

  return verbatim ? text?.trim() || undefined : localPart(text);
};

const documentationOf = (el: Element): string | undefined =>
  modelChildren(el, 'documentation')[0]
    ?.textContent?.trim()
    .slice(0, DOCUMENTATION_LIMIT) || undefined;

const eventInfoOf = (el: Element, kind: ShapeKind): EventInfo | undefined => {
  if (!(EVENT_KINDS as readonly string[]).includes(kind)) {
    return undefined;
  }
  const defined = modelChildren(el)
    .map((c) => c.localName.replace(/EventDefinition$/, ''))
    .filter((n, i, all) => EVENT_DEFINITION_SET.has(n) && all.indexOf(n) === i);
  const isParallelMultiple = el.getAttribute('parallelMultiple') === 'true';
  let definition: EventDefinitionKind = 'none';
  if (isParallelMultiple || defined.length > 1) {
    definition = 'multiple';
  } else if (defined.length === 1) {
    definition = defined[0] as EventDefinitionKind;
  }
  const interruptingAttr =
    kind === 'boundaryEvent' ? 'cancelActivity' : 'isInterrupting';

  return {
    definition,
    isInterrupting: el.getAttribute(interruptingAttr) !== 'false',
    isParallelMultiple,
  };
};

const activityInfoOf = (
  el: Element,
  kind: ShapeKind
): ActivityInfo | undefined => {
  if (!ACTIVITY_KINDS.has(kind)) {
    return undefined;
  }
  let loop: LoopKind = 'none';
  const multi = modelChildren(el, 'multiInstanceLoopCharacteristics')[0];
  if (multi) {
    loop =
      multi.getAttribute('isSequential') === 'true' ? 'sequential' : 'parallel';
  } else if (modelChildren(el, 'standardLoopCharacteristics').length > 0) {
    loop = 'standard';
  }

  return {
    loop,
    isForCompensation: el.getAttribute('isForCompensation') === 'true',
    triggeredByEvent: el.getAttribute('triggeredByEvent') === 'true',
  };
};

interface Scope {
  readonly processId?: string;
  readonly parentId?: string;
}

/** Walks the semantic part of the document into drafts the DI pass resolves against. */
class SemanticReader {
  readonly shapes = new Map<string, ShapeDraft>();
  readonly edges = new Map<string, Mutable<EdgeInfo>>();
  private readonly defaultFlows = new Set<string>();
  private readonly conditionalFlows = new Set<string>();
  private readonly dataObjectCollections = new Map<string, boolean>();
  private readonly pendingLaneRefs: Array<[string, string]> = [];

  read(definitions: Element) {
    modelChildren(definitions).forEach((el) => {
      switch (el.localName) {
        case 'process':
          this.walkScope(el, { processId: el.getAttribute('id') ?? undefined });

          break;
        case 'collaboration':
          this.readCollaboration(el);

          break;
        case 'dataStore':
          this.addShape(el, 'dataStore', {});

          break;
      }
    });
    this.resolve();
  }

  private readCollaboration(el: Element) {
    modelChildren(el).forEach((c) => {
      if (c.localName === 'participant') {
        this.addShape(c, 'participant', {
          processId: localPart(c.getAttribute('processRef')),
        });
      } else if (c.localName === 'messageFlow') {
        this.addEdge(c, 'messageFlow', {});
      } else if (c.localName === 'association') {
        this.addEdge(c, 'association', {});
      } else if (c.localName === 'textAnnotation' || c.localName === 'group') {
        this.addShape(c, c.localName, {});
      }
    });
  }

  private walkScope(scope: Element, ctx: Scope) {
    modelChildren(scope).forEach((el) => {
      const kind = el.localName;
      if (kind === 'laneSet') {
        this.walkLaneSet(el, ctx);
      } else if (kind === 'ioSpecification') {
        this.walkScope(el, ctx);
      } else if (kind === 'sequenceFlow' || kind === 'association') {
        this.addEdge(el, kind, ctx);
      } else if (
        SHAPE_KIND_SET.has(kind) &&
        kind !== 'participant' &&
        kind !== 'lane'
      ) {
        this.walkShape(el, kind as ShapeKind, ctx);
      }
    });
  }

  private walkShape(el: Element, kind: ShapeKind, ctx: Scope) {
    const shape = this.addShape(el, kind, ctx);
    if (!shape) {
      return;
    }
    const defaultFlow = localPart(el.getAttribute('default'));
    if (defaultFlow) {
      this.defaultFlows.add(defaultFlow);
    }
    modelChildren(el).forEach((c) => {
      if (c.localName === 'dataInputAssociation') {
        this.addDataAssociation(c, 'dataInputAssociation', shape.id, ctx);
      } else if (c.localName === 'dataOutputAssociation') {
        this.addDataAssociation(c, 'dataOutputAssociation', shape.id, ctx);
      }
    });
    if ((SUB_PROCESS_KINDS as readonly string[]).includes(kind)) {
      this.walkScope(el, { processId: ctx.processId, parentId: shape.id });
    }
  }

  private walkLaneSet(laneSet: Element, ctx: Scope, parentLane?: string) {
    modelChildren(laneSet, 'lane').forEach((laneEl) => {
      const lane = this.addShape(laneEl, 'lane', {
        processId: ctx.processId,
        parentId: parentLane,
      });
      if (!lane) {
        return;
      }
      modelChildren(laneEl, 'flowNodeRef').forEach((ref) => {
        const id = localPart(ref.textContent);
        const shape = id ? this.shapes.get(id) : undefined;
        if (shape) {
          shape.laneIds.push(lane.id);
        } else if (id) {
          this.pendingLaneRefs.push([id, lane.id]);
        }
      });
      modelChildren(laneEl, 'childLaneSet').forEach((child) =>
        this.walkLaneSet(child, ctx, lane.id)
      );
    });
  }

  private addShape(
    el: Element,
    kind: ShapeKind,
    ctx: Scope
  ): ShapeDraft | undefined {
    const id = el.getAttribute('id');
    if (!id || this.shapes.has(id)) {
      return undefined;
    }
    const isDataObject = kind === 'dataObject';
    const text =
      kind === 'textAnnotation' ? childText(el, 'text', true) : undefined;
    const refId =
      localPart(el.getAttribute('dataObjectRef')) ??
      localPart(el.getAttribute('dataStoreRef'));
    if (isDataObject) {
      this.dataObjectCollections.set(
        id,
        el.getAttribute('isCollection') === 'true'
      );
    }
    const shape: ShapeDraft = {
      id,
      kind,
      name: el.getAttribute('name') ?? text,
      documentation: documentationOf(el),
      processId: ctx.processId,
      laneIds: [],
      parentId: ctx.parentId,
      attachedToId: localPart(el.getAttribute('attachedToRef')),
      calledElement: localPart(el.getAttribute('calledElement')),
      refId,
      isCollection: el.getAttribute('isCollection') === 'true',
      state:
        modelChildren(el, 'dataState')[0]?.getAttribute('name') ?? undefined,
      event: eventInfoOf(el, kind),
      activity: activityInfoOf(el, kind),
      isParallelEventGateway:
        kind === 'eventBasedGateway' &&
        el.getAttribute('eventGatewayType') === 'Parallel',
    };
    this.shapes.set(id, shape);

    return shape;
  }

  private addEdge(
    el: Element,
    kind: 'sequenceFlow' | 'messageFlow' | 'association',
    ctx: Scope
  ) {
    const id = el.getAttribute('id');
    if (!id || this.edges.has(id)) {
      return;
    }
    const direction = (
      el.getAttribute('associationDirection') ?? 'None'
    ).toLowerCase();
    const known = ['one', 'both'].includes(direction);
    if (
      kind === 'sequenceFlow' &&
      modelChildren(el, 'conditionExpression').length > 0
    ) {
      this.conditionalFlows.add(id);
    }
    this.edges.set(id, {
      id,
      kind,
      name: el.getAttribute('name') ?? undefined,
      documentation: documentationOf(el),
      processId: ctx.processId,
      sourceId: localPart(el.getAttribute('sourceRef')),
      targetId: localPart(el.getAttribute('targetRef')),
      isDefault: false,
      isConditionalFromActivity: false,
      direction: known ? (direction as 'one' | 'both') : 'none',
    });
  }

  private addDataAssociation(
    el: Element,
    kind: 'dataInputAssociation' | 'dataOutputAssociation',
    ownerId: string,
    ctx: Scope
  ) {
    const id = el.getAttribute('id');
    if (!id || this.edges.has(id)) {
      return;
    }
    const source = childText(el, 'sourceRef');
    const target = childText(el, 'targetRef');
    this.edges.set(id, {
      id,
      kind,
      processId: ctx.processId,
      sourceId: kind === 'dataInputAssociation' ? source : ownerId,
      targetId: kind === 'dataInputAssociation' ? ownerId : target,
      isDefault: false,
      isConditionalFromActivity: false,
      direction: 'one',
    });
  }

  private resolve() {
    this.pendingLaneRefs.forEach(([nodeId, laneId]) =>
      this.shapes.get(nodeId)?.laneIds.push(laneId)
    );
    this.shapes.forEach((shape) => {
      if (shape.kind === 'dataObjectReference' && shape.refId) {
        shape.isCollection =
          shape.isCollection ||
          (this.dataObjectCollections.get(shape.refId) ?? false);
      }
    });
    this.edges.forEach((edge) => {
      edge.isDefault = this.defaultFlows.has(edge.id);
      const source = edge.sourceId ? this.shapes.get(edge.sourceId) : undefined;
      edge.isConditionalFromActivity =
        this.conditionalFlows.has(edge.id) &&
        source !== undefined &&
        ACTIVITY_KINDS.has(source.kind);
    });
  }
}

const numberAttr = (el: Element, name: string): number => {
  const raw = el.getAttribute(name);

  return raw === null || raw.trim() === '' ? Number.NaN : Number(raw);
};

export const boundsOf = (el: Element | undefined): Bounds | undefined => {
  if (!el) {
    return undefined;
  }
  const b = {
    x: numberAttr(el, 'x'),
    y: numberAttr(el, 'y'),
    width: numberAttr(el, 'width'),
    height: numberAttr(el, 'height'),
  };

  return Object.values(b).every(Number.isFinite) ? b : undefined;
};

const labelBounds = (el: Element): Bounds | undefined => {
  const label = childrenIn(el, BPMNDI_NS, 'BPMNLabel')[0];

  return label && boundsOf(childrenIn(label, DC_NS, 'Bounds')[0]);
};

const waypointsOf = (el: Element): Point[] =>
  childrenIn(el, DI_NS, 'waypoint')
    .map((w) => ({ x: numberAttr(w, 'x'), y: numberAttr(w, 'y') }))
    .filter((p) => Number.isFinite(p.x) && Number.isFinite(p.y));

export const diagramBounds = (
  shapes: readonly DiShape[],
  edges: readonly DiEdge[]
): Bounds =>
  unionBounds([
    ...shapes.flatMap((s) => (s.label ? [s.bounds, s.label] : [s.bounds])),
    ...edges.flatMap((e) => [
      ...e.points.map((p) => ({ x: p.x, y: p.y, width: 0, height: 0 })),
      ...(e.label ? [e.label] : []),
    ]),
  ]);

const unresolved = (kind: string, elementId?: string): BpmnWarning => ({
  code: 'unresolvedElement',
  message: `${kind} refers to unknown element ${elementId ?? '(none)'}`,
  elementId,
});

const isExpandedIn = (
  di: Element,
  info: ShapeInfo,
  reader: SemanticReader
): boolean => {
  const attr = di.getAttribute('isExpanded');
  if (attr !== null) {
    return attr === 'true';
  }
  if (info.kind === 'callActivity') {
    return false;
  }

  return [...reader.shapes.values()].some(
    (s) => s.parentId === info.id && s.kind !== 'lane'
  );
};

const readShape = (
  di: Element,
  reader: SemanticReader,
  warnings: BpmnWarning[]
): DiShape | undefined => {
  const elementId = localPart(di.getAttribute('bpmnElement'));
  const info = elementId ? reader.shapes.get(elementId) : undefined;
  const bounds = boundsOf(childrenIn(di, DC_NS, 'Bounds')[0]);
  if (!elementId || !info) {
    warnings.push(unresolved('BPMNShape', elementId));
  } else if (!bounds) {
    warnings.push({
      code: 'missingBounds',
      message: `BPMNShape ${elementId} has no usable Bounds`,
      elementId,
    });
  } else {
    return {
      elementId,
      bounds,
      label: labelBounds(di),
      isExpanded: isExpandedIn(di, info, reader),
      isHorizontal: di.getAttribute('isHorizontal') !== 'false',
      isMarkerVisible: di.getAttribute('isMarkerVisible') === 'true',
    };
  }

  return undefined;
};

const readEdge = (
  di: Element,
  reader: SemanticReader,
  warnings: BpmnWarning[]
): DiEdge | undefined => {
  const elementId = localPart(di.getAttribute('bpmnElement'));
  const points = waypointsOf(di);
  if (!elementId || !reader.edges.has(elementId)) {
    warnings.push(unresolved('BPMNEdge', elementId));
  } else if (points.length < 2) {
    warnings.push({
      code: 'missingWaypoints',
      message: `BPMNEdge ${elementId} has fewer than two waypoints`,
      elementId,
    });
  } else {
    return { elementId, points, label: labelBounds(di) };
  }

  return undefined;
};

const readDiagram = (
  el: Element,
  index: number,
  reader: SemanticReader,
  warnings: BpmnWarning[]
): BpmnDiagram => {
  const plane = childrenIn(el, BPMNDI_NS, 'BPMNPlane')[0];
  const planeChildren = childrenIn(plane ?? el, BPMNDI_NS);
  const shapes = planeChildren
    .filter((di) => di.localName === 'BPMNShape')
    .flatMap((di) => readShape(di, reader, warnings) ?? []);
  const edges = planeChildren
    .filter((di) => di.localName === 'BPMNEdge')
    .flatMap((di) => readEdge(di, reader, warnings) ?? []);

  return {
    id: el.getAttribute('id') ?? `diagram-${index}`,
    name: el.getAttribute('name') ?? undefined,
    rootElementId: localPart(plane?.getAttribute('bpmnElement')),
    shapes,
    edges,
    bounds: diagramBounds(shapes, edges),
  };
};

const errorOf = (
  doc: XMLDocument
): Extract<BpmnParseResult, { ok: false }> | undefined => {
  const parserError = doc.getElementsByTagName('parsererror')[0];
  if (parserError) {
    return {
      ok: false,
      reason: 'malformed',
      error: (parserError.textContent ?? 'Malformed XML').trim().slice(0, 300),
    };
  }
  const root = doc.documentElement;
  if (root.localName !== 'definitions' || root.namespaceURI !== MODEL_NS) {
    return {
      ok: false,
      reason: 'notBpmn',
      error:
        'Not a BPMN 2.0 document: the root must be a definitions element in the BPMN MODEL namespace',
    };
  }

  return undefined;
};

export const parseBpmnXml = (xml: string): BpmnParseResult => {
  const doc = new DOMParser().parseFromString(xml, 'application/xml');
  const failure = errorOf(doc);
  if (failure) {
    return failure;
  }
  const reader = new SemanticReader();
  reader.read(doc.documentElement);

  const warnings: BpmnWarning[] = [];
  let diagrams = childrenIn(doc.documentElement, BPMNDI_NS, 'BPMNDiagram').map(
    (el, i) => readDiagram(el, i, reader, warnings)
  );
  const generatedLayout = !diagrams.some((d) => d.shapes.length > 0);
  if (generatedLayout) {
    diagrams = [layoutModel(reader.shapes, reader.edges)];
    warnings.push({
      code: 'generatedLayout',
      message:
        'The document has no diagram information, so a layout was generated',
    });
  }

  return {
    ok: true,
    doc,
    model: {
      diagrams,
      shapes: reader.shapes,
      edges: reader.edges,
      warnings,
      generatedLayout,
    },
  };
};
