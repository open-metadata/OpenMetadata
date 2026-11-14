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

import { MODEL_NS } from '../components/governance/businessProcess/ProcessCanvas/bpmnParse.utils';
import { BusinessProcess } from '../generated/entity/data/businessProcess';
import { EntityHistory } from '../generated/type/entityHistory';

export const XML_DECLARATION = /^\s*<\?xml[^>]*\?>/;
const DECLARED_ENCODING = /^\s*<\?xml[^>]*\sencoding\s*=\s*["']([^"']+)["']/;
const ENCODING_ATTRIBUTE = /(encoding\s*=\s*)("[^"]*"|'[^']*')/;
const UTF16_BOMS: ReadonlyArray<[number, number, string]> = [
  [0xff, 0xfe, 'utf-16le'],
  [0xfe, 0xff, 'utf-16be'],
];
const DECLARATION_SCAN_BYTES = 200;

/** How a publish count reads in the UI. */
export const revisionLabel = (revision = 1) => `v${revision}`;

/** Decodes a BPMN file by its byte-order mark or declared encoding, falling back to UTF-8. */
export const decodeBpmnBytes = (input: ArrayBuffer | Uint8Array): string => {
  const bytes = input instanceof Uint8Array ? input : new Uint8Array(input);
  const head = bytes.subarray(0, 2);
  const bom = UTF16_BOMS.find(([a, b]) => head[0] === a && head[1] === b);
  const declared = DECLARED_ENCODING.exec(
    new TextDecoder('latin1').decode(bytes.subarray(0, DECLARATION_SCAN_BYTES))
  )?.[1];
  for (const label of [bom?.[2], declared]) {
    try {
      if (label) {
        return new TextDecoder(label).decode(bytes);
      }
    } catch {
      // an encoding this browser cannot decode falls through to UTF-8
    }
  }

  return new TextDecoder('utf-8').decode(bytes);
};

/**
 * `xml` with a declaration that names UTF-8 when it names an encoding. The browser sends a string as
 * UTF-8 whatever it declares, and the server decodes the bytes by the declaration.
 */
export const declareUtf8 = (xml: string): string =>
  xml.replace(XML_DECLARATION, (declaration) =>
    declaration.replace(ENCODING_ATTRIBUTE, '$1"UTF-8"')
  );

/**
 * The BPMN model elements of `doc` by id, the first of each id, leaving out DI and anything inside
 * `extensionElements`: the elements a link can name.
 */
export const elementsById = (doc: Document): Map<string, Element> => {
  const byId = new Map<string, Element>();
  Array.from(doc.getElementsByTagNameNS(MODEL_NS, '*')).forEach((el) => {
    const id = el.getAttribute('id');
    if (id && !byId.has(id) && !el.closest('extensionElements')) {
      byId.set(id, el);
    }
  });

  return byId;
};

/**
 * Entity version number to the label of the publish that version made. A version is a publish when
 * its revision differs from the next older version's: an owner or description edit after a publish
 * keeps the revision it carried.
 */
export const publishLabels = ({
  versions = [],
}: EntityHistory): ReadonlyMap<number, string> => {
  const snapshots = versions
    .map((v) => JSON.parse(v) as Pick<BusinessProcess, 'version' | 'document'>)
    .sort((a, b) => (a.version ?? 0) - (b.version ?? 0));

  return new Map(
    snapshots.flatMap(({ version, document }, i) => {
      const revision = document?.revision;

      return version !== undefined &&
        revision !== undefined &&
        revision !== snapshots[i - 1]?.document?.revision
        ? [[version, revisionLabel(revision)] as const]
        : [];
    })
  );
};
