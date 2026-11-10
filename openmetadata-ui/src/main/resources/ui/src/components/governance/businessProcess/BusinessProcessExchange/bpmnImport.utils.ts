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

import { isEmpty } from 'lodash';
import { ProcessCategory } from '../../../../generated/api/data/createBusinessProcess';
import { decodeBpmnBytes } from '../../../../utils/BpmnDocumentUtils';
import { ShapeInfo } from '../ProcessCanvas/bpmn.types';
import {
  editXml,
  writeGeneratedDiagram,
  xmlParseError,
} from '../ProcessCanvas/bpmnEdit.utils';
import { modelChildren, parseBpmnXml } from '../ProcessCanvas/bpmnParse.utils';
import { ImportError, MAX_IMPORT_BYTES, OM_NS } from './bpmnExchange.constants';

export interface ImportedAsset {
  elementId: string;
  type: string;
  fullyQualifiedName: string;
}

export interface ImportSummary {
  elements: number;
  flows: number;
  /** false when the file had no BPMNDI and the layout was generated */
  hasLayout: boolean;
  /** elements the file keeps and the canvas draws, but the palette cannot create or edit */
  keptElements: number;
}

export interface ImportedProcess {
  /** UTF-8 document with a diagram and without om: links or entity fields */
  xml: string;
  processId?: string;
  displayName?: string;
  description?: string;
  domain?: string;
  owner?: string;
  category?: ProcessCategory;
  assets: ImportedAsset[];
  summary: ImportSummary;
}

export type ImportResult =
  | { ok: true; process: ImportedProcess }
  | { ok: false; error: ImportError };

/** Root definitions that a data reference points to; they have no shape of their own to count or edit. */
const DATA_DEFINITIONS: ReadonlySet<string> = new Set([
  'dataStore',
  'dataObject',
]);
const CATEGORIES: readonly string[] = Object.values(ProcessCategory);
const TIMER_OR_MESSAGE: readonly string[] = ['timer', 'message'];
const PLAIN_EDITABLE: ReadonlySet<string> = new Set([
  'startEvent',
  'endEvent',
  'task',
  'userTask',
  'serviceTask',
  'scriptTask',
  'sendTask',
  'receiveTask',
  'manualTask',
  'businessRuleTask',
  'subProcess',
  'exclusiveGateway',
  'parallelGateway',
  'inclusiveGateway',
  'eventBasedGateway',
  'dataObjectReference',
  'dataStoreReference',
  'textAnnotation',
  'participant',
  'lane',
]);

/** Whether the palette can create this shape, so the designer lets the user edit it as such. */
export const isEditableShape = ({ kind, event }: ShapeInfo): boolean =>
  PLAIN_EDITABLE.has(kind) ||
  (kind === 'intermediateCatchEvent' &&
    TIMER_OR_MESSAGE.includes(event?.definition ?? 'none'));

const omAttribute = (el: Element, name: string) =>
  el.getAttributeNS(OM_NS, name)?.trim() || undefined;

const documentationOf = (process: Element) =>
  modelChildren(process, 'documentation')[0]?.textContent?.trim() || undefined;

const elementIdOf = (extension: Element): string | undefined =>
  extension.parentElement?.getAttribute('id') ?? undefined;

/** Reads the om:dataAsset links out of the document and removes them, with the emptied extensionElements. */
const takeAssets = (doc: Document): ImportedAsset[] =>
  Array.from(doc.getElementsByTagNameNS(OM_NS, 'dataAsset')).flatMap((el) => {
    const extension = el.parentElement;
    const asset = {
      elementId: extension ? elementIdOf(extension) : undefined,
      type: el.getAttribute('type') ?? '',
      fullyQualifiedName: el.getAttribute('fullyQualifiedName') ?? '',
    };
    el.remove();
    if (extension && extension.children.length === 0) {
      extension.remove();
    }

    return asset.elementId && asset.type && asset.fullyQualifiedName
      ? [asset as ImportedAsset]
      : [];
  });

const countSummary = (
  parsed: ReturnType<typeof parseBpmnXml> & { ok: true }
): ImportSummary => {
  const { edges, generatedLayout } = parsed.model;
  const shapes = [...parsed.model.shapes.values()].filter(
    ({ kind }) => !DATA_DEFINITIONS.has(kind)
  );
  const flows = [...edges.values()].filter(
    ({ kind }) => kind === 'sequenceFlow' || kind === 'messageFlow'
  );

  return {
    elements: shapes.length,
    flows: flows.length,
    hasLayout: !generatedLayout,
    keptElements: shapes.filter((s) => !isEditableShape(s)).length,
  };
};

const importXml = (text: string): ImportResult => {
  if (/<!DOCTYPE/i.test(text)) {
    return { ok: false, error: { code: 'dtd' } };
  }
  const malformed = xmlParseError(text);
  if (malformed) {
    return { ok: false, error: { code: 'malformedXml', detail: malformed } };
  }
  const parsed = parseBpmnXml(text);
  if (!parsed.ok) {
    return { ok: false, error: { code: 'notBpmn', detail: parsed.error } };
  }
  const { diagrams, generatedLayout, shapes } = parsed.model;
  const meta: Omit<ImportedProcess, 'xml' | 'summary' | 'assets'> = {};
  const { xml, result: assets } = editXml(text, (doc) => {
    const process = modelChildren(doc.documentElement, 'process')[0];
    if (process) {
      const category = omAttribute(process, 'category');
      meta.processId = process.getAttribute('id') ?? undefined;
      meta.displayName = process.getAttribute('name')?.trim() || undefined;
      meta.description = documentationOf(process);
      meta.domain = omAttribute(process, 'domain');
      meta.owner = omAttribute(process, 'owner');
      meta.category = CATEGORIES.includes(category ?? '')
        ? (category as ProcessCategory)
        : undefined;
      ['domain', 'owner', 'category'].forEach((name) =>
        process.removeAttributeNS(OM_NS, name)
      );
    }
    if (generatedLayout && diagrams[0]) {
      writeGeneratedDiagram(doc, diagrams[0], shapes);
    }

    return takeAssets(doc);
  });

  return {
    ok: true,
    process: { ...meta, xml, assets, summary: countSummary(parsed) },
  };
};

interface JsonStep {
  id?: string;
  dataAssets?: { fullyQualifiedName?: string; type?: string }[];
}

const stringOf = (value: unknown) =>
  typeof value === 'string' && value.trim() ? value.trim() : undefined;

const stepAssets = (steps: unknown): ImportedAsset[] =>
  (Array.isArray(steps) ? steps : []).flatMap((step: JsonStep) =>
    (step.dataAssets ?? []).flatMap(({ fullyQualifiedName, type }) =>
      step.id && fullyQualifiedName && type
        ? [{ elementId: step.id, type, fullyQualifiedName }]
        : []
    )
  );

const mergeAssets = (first: ImportedAsset[], second: ImportedAsset[]) => {
  const all = [...first, ...second];

  return all.filter(
    (asset, i) =>
      all.findIndex(
        (a) =>
          a.elementId === asset.elementId &&
          a.fullyQualifiedName === asset.fullyQualifiedName
      ) === i
  );
};

/** The fields a JSON file states itself, which win over what its document carries. */
const fieldOverrides = (
  json: Record<string, unknown>,
  process: ImportedProcess
) => {
  const owners = Array.isArray(json.owners) ? json.owners : [];
  const category = stringOf(json.processCategory);

  return {
    processId: stringOf(json.name) ?? process.processId,
    displayName: stringOf(json.displayName) ?? process.displayName,
    description: stringOf(json.description) ?? process.description,
    domain: stringOf(json.domain) ?? process.domain,
    owner: stringOf(owners[0]) ?? process.owner,
    category: CATEGORIES.includes(category ?? '')
      ? (category as ProcessCategory)
      : process.category,
  };
};

const parseJsonObject = (
  text: string
): { json: Record<string, unknown> } | { error: ImportError } => {
  try {
    return { json: JSON.parse(text) };
  } catch (error) {
    return {
      error: { code: 'malformedJson', detail: (error as Error).message },
    };
  }
};

const importJson = (text: string): ImportResult => {
  const parsed = parseJsonObject(text);
  if ('error' in parsed) {
    return { ok: false, error: parsed.error };
  }
  const { json } = parsed;
  const bpmnXml = stringOf(json?.bpmnXml);
  if (!bpmnXml) {
    return { ok: false, error: { code: 'jsonWithoutXml' } };
  }
  const result = importXml(bpmnXml);
  if (!result.ok) {
    return result;
  }
  const { process } = result;

  return {
    ok: true,
    process: {
      ...process,
      ...fieldOverrides(json, process),
      assets: mergeAssets(process.assets, stepAssets(json.steps)),
    },
  };
};

/** Reads a business process out of a .bpmn or .xml document, or the JSON export that carries one. */
export const parseImport = (text: string): ImportResult => {
  const trimmed = text.trim();
  if (isEmpty(trimmed)) {
    return { ok: false, error: { code: 'empty' } };
  }

  return trimmed.startsWith('{') ? importJson(trimmed) : importXml(trimmed);
};

export type ImportInput = { text: string } | { error: ImportError };

/** Reads a picked or dropped file; one over the cap is refused before its bytes are read. */
export const readImportFile = async (file: File): Promise<ImportInput> =>
  file.size > MAX_IMPORT_BYTES
    ? { error: { code: 'tooLarge' } }
    : { text: decodeBpmnBytes(new Uint8Array(await file.arrayBuffer())) };

export const resultOf = (input: ImportInput): ImportResult =>
  'error' in input
    ? { ok: false, error: input.error }
    : parseImport(input.text);
