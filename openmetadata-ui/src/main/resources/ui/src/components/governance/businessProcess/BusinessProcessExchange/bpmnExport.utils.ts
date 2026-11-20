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

import { BusinessProcessLinks } from '../../../../generated/api/data/businessProcessLinks';
import { BusinessProcess } from '../../../../generated/entity/data/businessProcess';
import { elementsById } from '../../../../utils/BpmnDocumentUtils';
import { slugify } from '../../../../utils/StringUtils';
import {
  EVENT_KINDS,
  GATEWAY_KINDS,
  SUB_PROCESS_KINDS,
  TASK_KINDS,
} from '../ProcessCanvas/bpmn.types';
import { OM_NS, XMLNS_NS } from '../ProcessCanvas/bpmnEdit.constants';
import { editXml } from '../ProcessCanvas/bpmnEdit.utils';
import {
  modelChildren,
  MODEL_NS,
  parseBpmnXml,
} from '../ProcessCanvas/bpmnParse.utils';

const STEP_KINDS: ReadonlySet<string> = new Set([
  ...EVENT_KINDS,
  ...TASK_KINDS,
  'callActivity',
  ...SUB_PROCESS_KINDS,
  ...GATEWAY_KINDS,
]);

/** A link the caller may see; entities the caller cannot view never reach an export. */
export interface ExportLink {
  elementId: string;
  entity: { type: string; fullyQualifiedName?: string };
}

export interface ExportSource {
  /** the loaded document, as the designer or the list holds it */
  xml: string;
  businessProcess: Pick<
    BusinessProcess,
    'name' | 'displayName' | 'description' | 'domains' | 'owners' | 'document'
  > &
    Partial<Pick<BusinessProcess, 'processCategory'>>;
  links: readonly ExportLink[];
}

/** What an export of the open process writes: its document, and the links that still resolve to an asset. */
export const exportSourceOf = (
  xml: string,
  businessProcess: ExportSource['businessProcess'],
  links?: BusinessProcessLinks
): ExportSource => ({
  xml,
  businessProcess,
  links: (links?.links ?? []).filter(
    ({ dangling, deleted }) => !dangling && !deleted
  ),
});

export interface ExportedAsset {
  fullyQualifiedName: string;
  type: string;
}

export const exportFileName = (
  { displayName, name }: Pick<BusinessProcess, 'displayName' | 'name'>,
  extension: 'bpmn' | 'json' | 'svg'
) => `${slugify(displayName || name) || 'business-process'}.${extension}`;

const assetOf = ({ entity }: ExportLink): ExportedAsset | undefined =>
  entity.fullyQualifiedName
    ? { fullyQualifiedName: entity.fullyQualifiedName, type: entity.type }
    : undefined;

const omPrefix = (doc: Document): string => {
  const root = doc.documentElement;
  const existing = root.lookupPrefix(OM_NS);
  if (existing) {
    return existing;
  }
  root.setAttributeNS(XMLNS_NS, 'xmlns:om', OM_NS);

  return 'om';
};

const extensionOf = (el: Element): Element => {
  const existing = modelChildren(el, 'extensionElements')[0];
  if (existing) {
    return existing;
  }
  const created = el.ownerDocument.createElementNS(
    MODEL_NS,
    el.prefix ? `${el.prefix}:extensionElements` : 'extensionElements'
  );
  const documentation = modelChildren(el, 'documentation').at(-1);
  if (documentation) {
    documentation.after(created);
  } else {
    el.prepend(created);
  }

  return created;
};

/** The loaded document with the entity's fields on its process and one om:dataAsset per visible link. */
export const toBpmnFile = ({ xml, businessProcess, links }: ExportSource) =>
  editXml(xml, (doc) => {
    const prefix = omPrefix(doc);
    const process = modelChildren(doc.documentElement, 'process')[0];
    const fields = {
      domain:
        businessProcess.domains?.[0]?.fullyQualifiedName ??
        businessProcess.domains?.[0]?.name,
      owner: businessProcess.owners?.[0]?.name,
      category: businessProcess.processCategory,
    };
    Object.entries(fields).forEach(([name, value]) => {
      if (process && value) {
        process.setAttributeNS(OM_NS, `${prefix}:${name}`, value);
      }
    });
    const byId = elementsById(doc);
    links.forEach((link) => {
      const el = byId.get(link.elementId);
      const asset = assetOf(link);
      if (el && asset) {
        const dataAsset = doc.createElementNS(OM_NS, `${prefix}:dataAsset`);
        dataAsset.setAttribute('type', asset.type);
        dataAsset.setAttribute('fullyQualifiedName', asset.fullyQualifiedName);
        extensionOf(el).append(dataAsset);
      }
    });
  }).xml;

const omProperty = (el: Element | undefined, name: string) =>
  Array.from(el?.getElementsByTagNameNS(OM_NS, 'property') ?? [])
    .find((p) => p.getAttribute('name') === name)
    ?.getAttribute('value') ?? undefined;

type ParsedDocument = ReturnType<typeof parseBpmnXml>;

const uniqueAssets = (assets: ExportedAsset[]) =>
  assets.filter(
    (a, i) =>
      assets.findIndex(
        (b) =>
          b.fullyQualifiedName === a.fullyQualifiedName && b.type === a.type
      ) === i
  );

const stepsOf = (
  parsed: ParsedDocument,
  byId: Map<string, Element>,
  links: readonly ExportLink[]
) => {
  if (!parsed.ok) {
    return [];
  }
  const { shapes } = parsed.model;

  return [...shapes.values()]
    .filter((s) => STEP_KINDS.has(s.kind))
    .map((s) => {
      const lane = shapes.get(s.laneIds.at(-1) ?? '')?.name;
      const performer = omProperty(byId.get(s.id), 'performer');
      const targetTime = omProperty(byId.get(s.id), 'targetTime');
      const dataAssets = links
        .filter((l) => l.elementId === s.id)
        .flatMap((l) => assetOf(l) ?? []);

      return {
        id: s.id,
        type: s.kind,
        name: s.name ?? '',
        ...(lane && { lane }),
        ...(performer && { performer }),
        ...(targetTime && { targetTime }),
        ...(dataAssets.length > 0 && { dataAssets }),
      };
    });
};

const flowsOf = (parsed: ParsedDocument, byId: Map<string, Element>) =>
  parsed.ok
    ? [...parsed.model.edges.values()]
        .filter((e) => e.kind === 'sequenceFlow')
        .map((e) => {
          const el = byId.get(e.id);
          const condition = el
            ? modelChildren(el, 'conditionExpression')[0]?.textContent?.trim()
            : undefined;

          return {
            id: e.id,
            from: e.sourceId,
            to: e.targetId,
            ...(e.name && { name: e.name }),
            ...(condition && { condition }),
            ...(e.isDefault && { default: true }),
          };
        })
    : [];

const fieldsOf = ({ businessProcess }: ExportSource) => {
  const [domain] = businessProcess.domains ?? [];

  return {
    name: businessProcess.name,
    displayName: businessProcess.displayName ?? businessProcess.name,
    description: businessProcess.description ?? '',
    domain: domain?.fullyQualifiedName ?? domain?.name ?? null,
    owners: (businessProcess.owners ?? []).flatMap((o) => o.name ?? []),
    processCategory: businessProcess.processCategory ?? null,
    version: businessProcess.document?.revision ?? 0,
  };
};

/**
 * The Business process JSON of AC-10.4: the fields, steps, flows and links,
 * plus the whole document so it re-imports losslessly.
 */
export const toJsonFile = (source: ExportSource): string => {
  const bpmnXml = toBpmnFile(source);
  const parsed = parseBpmnXml(bpmnXml);
  const byId = parsed.ok
    ? elementsById(parsed.doc)
    : new Map<string, Element>();

  return JSON.stringify(
    {
      ...fieldsOf(source),
      lanes: parsed.ok
        ? [...parsed.model.shapes.values()]
            .filter((s) => s.kind === 'lane')
            .map((s) => s.name ?? s.id)
        : [],
      steps: stepsOf(parsed, byId, source.links),
      flows: flowsOf(parsed, byId),
      dataAssets: uniqueAssets(source.links.flatMap((l) => assetOf(l) ?? [])),
      bpmnXml,
    },
    null,
    2
  );
};
