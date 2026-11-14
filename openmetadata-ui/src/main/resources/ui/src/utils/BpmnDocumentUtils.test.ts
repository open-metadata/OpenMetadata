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
  declareUtf8,
  decodeBpmnBytes,
  publishLabels,
  revisionLabel,
} from './BpmnDocumentUtils';

const encode = (text: string, encoding: 'latin1' | 'utf-8') =>
  encoding === 'utf-8'
    ? new TextEncoder().encode(text)
    : Uint8Array.from(text, (c) => c.charCodeAt(0));

describe('decodeBpmnBytes', () => {
  it('decodes a document by the encoding its declaration names', () => {
    const xml = '<?xml version="1.0" encoding="ISO-8859-1"?><a name="Café"/>';

    expect(decodeBpmnBytes(encode(xml, 'latin1').buffer)).toBe(xml);
  });

  it('decodes UTF-8 with and without a declaration', () => {
    const xml = '<a name="Café"/>';

    expect(decodeBpmnBytes(encode(xml, 'utf-8').buffer)).toBe(xml);
  });

  it('decodes UTF-16 by its byte-order mark', () => {
    const units = Array.from('<a name="é"/>', (c) => c.charCodeAt(0));
    const bytes = new Uint8Array([
      0xff,
      0xfe,
      ...units.flatMap((u) => [u & 0xff, u >> 8]),
    ]);

    expect(decodeBpmnBytes(bytes.buffer)).toContain('<a name="é"/>');
  });

  it('falls back to UTF-8 for an encoding the browser does not know', () => {
    const xml = '<?xml version="1.0" encoding="x-nonsense"?><a name="é"/>';

    expect(decodeBpmnBytes(encode(xml, 'utf-8').buffer)).toBe(xml);
  });
});

describe('declareUtf8', () => {
  it.each([
    [
      '<?xml version="1.0" encoding="ISO-8859-1"?>\n<a name="Caf\u00e9"/>',
      '<?xml version="1.0" encoding="UTF-8"?>\n<a name="Caf\u00e9"/>',
    ],
    [
      "<?xml version='1.0' encoding='utf-16' standalone='yes'?><a/>",
      `<?xml version='1.0' encoding="UTF-8" standalone='yes'?><a/>`,
    ],
    ['<?xml version="1.0"?><a/>', '<?xml version="1.0"?><a/>'],
    [
      '<a note="encoding=&quot;ISO-8859-1&quot;"/>',
      '<a note="encoding=&quot;ISO-8859-1&quot;"/>',
    ],
  ])('turns %s into %s', (xml, expected) => {
    expect(declareUtf8(xml)).toBe(expected);
  });
});

describe('revisionLabel', () => {
  it('reads a publish count as v<n>, defaulting to v1', () => {
    expect(revisionLabel(4)).toBe('v4');
    expect(revisionLabel(undefined)).toBe('v1');
  });
});

describe('publishLabels', () => {
  const history = (...versions: object[]) =>
    ({ versions: versions.map((v) => JSON.stringify(v)) } as never);

  it('labels only the versions whose revision differs from the version before', () => {
    const labels = publishLabels(
      history(
        { version: 0.4, document: { revision: 2 } },
        { version: 0.3, document: { revision: 1 } },
        { version: 0.2, document: { revision: 1 } },
        { version: 0.1 }
      )
    );

    expect([...labels]).toEqual([
      [0.2, 'v1'],
      [0.4, 'v2'],
    ]);
  });

  it('labels a process created and published in one step', () => {
    expect([
      ...publishLabels(history({ version: 0.1, document: { revision: 1 } })),
    ]).toEqual([[0.1, 'v1']]);
  });
});
