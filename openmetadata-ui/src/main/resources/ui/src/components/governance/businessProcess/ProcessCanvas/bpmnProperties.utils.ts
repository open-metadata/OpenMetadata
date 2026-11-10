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
  AddKind,
  CATCH_EVENT_DEFINITIONS,
  KIND_FAMILIES,
  OM_NS,
} from './bpmnEdit.constants';
import {
  addEventDefinition,
  addRoot,
  create,
  elementOf,
  find,
  insertAfter,
  newId,
  rename,
  SHAPE_ATTRS,
} from './bpmnEdit.utils';
import {
  BPMNDI_NS,
  childrenIn,
  localPart,
  modelChildren,
  MODEL_NS,
} from './bpmnParse.utils';
import { ShapeInfo } from './bpmn.types';

const XML_NAME = /^[A-Za-z_][\w.-]*$/;
const GATEWAYS_WITH_DEFAULT = new Set(['exclusiveGateway', 'inclusiveGateway']);
const ID_REFERENCES = ['bpmnElement', 'processRef', 'calledElement'];
const SWITCH_DROPPED_ATTRS = [
  'scriptFormat',
  'implementation',
  'operationRef',
  'messageRef',
  'instantiate',
  'eventGatewayType',
  'dataObjectRef',
  'dataStoreRef',
];
const DI_KIND_ATTRS = ['isMarkerVisible', 'isExpanded'];

export const isXmlName = (value: string) => XML_NAME.test(value);

const setAttr = (el: Element, name: string, value?: string): boolean => {
  if ((el.getAttribute(name) ?? undefined) === (value || undefined)) {
    return false;
  }
  if (value) {
    el.setAttribute(name, value);
  } else {
    el.removeAttribute(name);
  }

  return true;
};

const setChildText = (
  child: Element | undefined,
  text: string,
  make: () => Element
): boolean => {
  if (!text) {
    child?.remove();

    return Boolean(child);
  }
  if (child?.textContent === text) {
    return false;
  }
  const node = child ?? make();
  node.textContent = text;

  return true;
};

const writeDocumentation = (el: Element, text: string): boolean => {
  const existing = modelChildren(el, 'documentation')[0];
  const doc = el.ownerDocument;

  return setChildText(existing, text, () => {
    const node = create(doc, MODEL_NS, 'documentation');
    el.prepend(node);

    return node;
  });
};

/** Sets or clears the documentation of an element. */
export const setDocumentation = (
  doc: Document,
  args: { id: string; text: string }
): boolean => {
  const el = find(doc, args.id);

  return el ? writeDocumentation(el, args.text) : false;
};

/** Adds, changes or (with an empty value) removes an `om:property` of an element, keeping other extension content. */
export const setOmProperty = (
  doc: Document,
  args: { id: string; name: string; value: string }
): boolean => {
  const el = find(doc, args.id);
  if (!el) {
    return false;
  }
  const extension = modelChildren(el, 'extensionElements')[0];
  const property = extension
    ? childrenIn(extension, OM_NS, 'property').find(
        (p) => p.getAttribute('name') === args.name
      )
    : undefined;
  if (!args.value) {
    property?.remove();
    if (extension && extension.children.length === 0) {
      extension.remove();
    }

    return Boolean(property);
  }
  if (property) {
    return setAttr(property, 'value', args.value);
  }
  let host = extension;
  if (!host) {
    host = create(doc, MODEL_NS, 'extensionElements');
    insertAfter(el, host, ['documentation']);
  }
  host.append(
    create(doc, OM_NS, 'property', { name: args.name, value: args.value })
  );

  return true;
};

/** Sets the wait duration of a timer event. */
export const setTimerDuration = (
  doc: Document,
  args: { id: string; value: string }
): boolean => {
  const el = find(doc, args.id);
  const definition = el && modelChildren(el, 'timerEventDefinition')[0];
  if (!definition) {
    return false;
  }
  let duration = modelChildren(definition, 'timeDuration')[0];
  if (!duration) {
    ['timeDate', 'timeCycle'].forEach((name) =>
      modelChildren(definition, name).forEach((c) => c.remove())
    );
    duration = create(doc, MODEL_NS, 'timeDuration');
    definition.append(duration);
  }
  if (duration.textContent === args.value) {
    return false;
  }
  duration.textContent = args.value;

  return true;
};

/** Sets the script text and format of a script task; an omitted part is left alone. */
export const setScript = (
  doc: Document,
  args: { id: string; script?: string; format?: string }
): boolean => {
  const el = find(doc, args.id);
  if (el?.localName !== 'scriptTask') {
    return false;
  }
  let changed = false;
  if (args.script !== undefined) {
    changed = setChildText(modelChildren(el, 'script')[0], args.script, () => {
      const node = create(doc, MODEL_NS, 'script');
      el.append(node);

      return node;
    });
  }
  if (args.format !== undefined) {
    changed = setAttr(el, 'scriptFormat', args.format) || changed;
  }

  return changed;
};

const referencesTo = (doc: Document, id: string) =>
  Array.from(
    doc.getElementsByTagNameNS(MODEL_NS, 'messageEventDefinition')
  ).filter((d) => localPart(d.getAttribute('messageRef')) === id);

const ownMessage = (doc: Document, refId?: string) => {
  const message = refId ? find(doc, refId) : undefined;

  return refId && referencesTo(doc, refId).length > 1 ? undefined : message;
};

/**
 * Names the message a message event waits for. A message used only by this event is renamed in
 * place; otherwise a new bpmn:message is created, so the file stays valid and other events keep theirs.
 */
export const setMessageRef = (
  doc: Document,
  args: { id: string; name: string }
): boolean => {
  const el = find(doc, args.id);
  const definition = el && modelChildren(el, 'messageEventDefinition')[0];
  if (!definition) {
    return false;
  }
  const refId = localPart(definition.getAttribute('messageRef'));
  const owned = ownMessage(doc, refId);
  if (!args.name) {
    definition.removeAttribute('messageRef');
    owned?.remove();

    return Boolean(refId);
  }
  if (owned) {
    return setAttr(owned, 'name', args.name);
  }
  const created = create(doc, MODEL_NS, 'message', {
    id: newId(doc, 'message'),
    name: args.name,
  });
  addRoot(doc, created);
  definition.setAttribute('messageRef', created.getAttribute('id') ?? '');

  return true;
};

/** Marks `flowId` as the default flow of a gateway, or clears the default when `flowId` is absent. */
export const setDefaultFlow = (
  doc: Document,
  args: { gatewayId: string; flowId?: string }
): boolean => {
  const gateway = find(doc, args.gatewayId);
  if (!gateway || !GATEWAYS_WITH_DEFAULT.has(gateway.localName)) {
    return false;
  }
  if (!args.flowId) {
    return setAttr(gateway, 'default');
  }
  const flow = find(doc, args.flowId);
  if (localPart(flow?.getAttribute('sourceRef')) !== args.gatewayId) {
    return false;
  }
  const conditions = modelChildren(flow as Element, 'conditionExpression');
  conditions.forEach((c) => c.remove());

  return setAttr(gateway, 'default', args.flowId) || conditions.length > 0;
};

/** Sets the condition expression of a sequence flow; a flow with a condition is no longer its gateway's default. */
export const setCondition = (
  doc: Document,
  args: { flowId: string; expression: string }
): boolean => {
  const flow = find(doc, args.flowId);
  if (flow?.localName !== 'sequenceFlow') {
    return false;
  }
  const source = find(doc, localPart(flow.getAttribute('sourceRef')) ?? '');
  if (args.expression && source?.getAttribute('default') === args.flowId) {
    source.removeAttribute('default');
  }

  return setChildText(
    modelChildren(flow, 'conditionExpression')[0],
    args.expression,
    () => {
      const node = create(doc, MODEL_NS, 'conditionExpression');
      insertAfter(flow, node, ['documentation', 'extensionElements']);

      return node;
    }
  );
};

const shapeDi = (doc: Document, id: string) =>
  Array.from(doc.getElementsByTagNameNS(BPMNDI_NS, 'BPMNShape')).find(
    (s) => localPart(s.getAttribute('bpmnElement')) === id
  );

/** The palette kind an element currently is, or undefined for one that no family covers. */
export const addKindOf = (info: ShapeInfo): AddKind | undefined => {
  const eventKind = info.event?.definition === 'timer' ? 'Timer' : 'Message';
  const kind: string =
    info.kind === 'intermediateCatchEvent'
      ? `intermediate${eventKind}`
      : info.kind;

  return KIND_FAMILIES.flat().find((k) => k === kind);
};

export const familyOf = (info: ShapeInfo): readonly AddKind[] => {
  const kind = addKindOf(info);

  return KIND_FAMILIES.find((family) => family.some((k) => k === kind)) ?? [];
};

/**
 * Turns an element into another kind of its family. The id, name, flows, documentation, extension
 * elements and diagram shape stay; attributes and children that only the old kind allows go.
 */
export const switchKind = (
  doc: Document,
  args: { id: string; kind: AddKind }
): boolean => {
  const el = find(doc, args.id);
  if (!el) {
    return false;
  }
  const tag = elementOf(args.kind);
  const definition =
    CATCH_EVENT_DEFINITIONS[args.kind as keyof typeof CATCH_EVENT_DEFINITIONS];
  const hasDefinition = definition
    ? modelChildren(el, definition).length > 0
    : true;
  if (el.localName === tag && hasDefinition) {
    return false;
  }
  const next = create(doc, MODEL_NS, tag);
  Array.from(el.attributes)
    .filter((a) => !SWITCH_DROPPED_ATTRS.includes(a.name))
    .filter((a) => a.name !== 'default' || GATEWAYS_WITH_DEFAULT.has(tag))
    .forEach((a) => next.setAttribute(a.name, a.value));
  Array.from(el.children).forEach((child) => {
    const isOwnedByOldKind =
      child.localName === 'script' ||
      child.localName.endsWith('EventDefinition');
    if (!isOwnedByOldKind) {
      next.append(child);
    }
  });
  addEventDefinition(next, args.kind);
  el.replaceWith(next);
  const di = shapeDi(doc, args.id);
  if (di) {
    DI_KIND_ATTRS.forEach((a) => di.removeAttribute(a));
    Object.entries(SHAPE_ATTRS[args.kind] ?? {}).forEach(([k, v]) => {
      if (DI_KIND_ATTRS.includes(k)) {
        di.setAttribute(k, String(v));
      }
    });
  }

  return true;
};

const rebindReferences = (doc: Document, from: string, to: string) =>
  Array.from(doc.getElementsByTagName('*')).forEach((el) =>
    ID_REFERENCES.forEach((name) => {
      const value = el.getAttribute(name);
      if (localPart(value) === from) {
        const prefix = value?.includes(':') ? `${value.split(':')[0]}:` : '';
        el.setAttribute(name, `${prefix}${to}`);
      }
    })
  );

/** Mirrors the business process's name, description and process id into the bpmn:process element and its references. */
export const setProcessMeta = (
  doc: Document,
  args: { name?: string; documentation?: string; id?: string }
): boolean => {
  const root = doc.getElementsByTagNameNS(MODEL_NS, 'process')[0];
  if (!root) {
    return false;
  }
  let changed = false;
  const oldId = root.getAttribute('id') ?? '';
  if (args.id && args.id !== oldId) {
    if (doc.querySelector(`[id="${args.id}"]`)) {
      return false;
    }
    root.setAttribute('id', args.id);
    rebindReferences(doc, oldId, args.id);
    changed = true;
  }
  if (args.name !== undefined) {
    changed = setAttr(root, 'name', args.name) || changed;
  }
  if (args.documentation !== undefined) {
    changed = writeDocumentation(root, args.documentation) || changed;
  }

  return changed;
};

/** One edit made in the properties panel; each is a pure edit of the document. */
export type PropertyChange =
  | { type: 'name'; id: string; value: string }
  | { type: 'documentation'; id: string; value: string }
  | { type: 'property'; id: string; name: string; value: string }
  | { type: 'kind'; id: string; kind: AddKind }
  | { type: 'timer'; id: string; value: string }
  | { type: 'script'; id: string; script?: string; format?: string }
  | { type: 'message'; id: string; value: string }
  | { type: 'defaultFlow'; gatewayId: string; flowId?: string }
  | { type: 'condition'; flowId: string; value: string };

export const applyChange = (doc: Document, change: PropertyChange): boolean => {
  switch (change.type) {
    case 'name':
      return Boolean(rename(doc, { id: change.id, name: change.value }));
    case 'documentation':
      return setDocumentation(doc, { id: change.id, text: change.value });
    case 'property':
      return setOmProperty(doc, change);
    case 'kind':
      return switchKind(doc, change);
    case 'timer':
      return setTimerDuration(doc, change);
    case 'script':
      return setScript(doc, change);
    case 'message':
      return setMessageRef(doc, { id: change.id, name: change.value });
    case 'defaultFlow':
      return setDefaultFlow(doc, change);
    case 'condition':
      return setCondition(doc, {
        flowId: change.flowId,
        expression: change.value,
      });
  }
};

/** Keystrokes in one field share a key, so the history folds them into one undo step. */
export const coalesceKeyOf = (change: PropertyChange): string | undefined => {
  switch (change.type) {
    case 'kind':
    case 'defaultFlow':
      return undefined;
    case 'property':
      return `${change.type}:${change.id}:${change.name}`;
    case 'condition':
      return `${change.type}:${change.flowId}`;
    case 'script':
      return `${change.type}:${change.id}:${
        change.format === undefined ? 'script' : 'format'
      }`;
    default:
      return `${change.type}:${change.id}`;
  }
};

/** True when another element already has `id`, so the process cannot take it as its own id. */
export const isIdInUse = (doc: Document, id: string): boolean =>
  id !==
    doc.getElementsByTagNameNS(MODEL_NS, 'process')[0]?.getAttribute('id') &&
  Boolean(doc.querySelector(`[id="${id}"]`));
