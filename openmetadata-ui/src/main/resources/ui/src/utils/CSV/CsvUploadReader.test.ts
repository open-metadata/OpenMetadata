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
import { readCsvRows, readCsvUpload } from './CsvUploadReader';

const EXPECTATIONS = {
  expectedHeaders: ['name*', 'description'],
  requiredHeaders: ['name*'],
};

describe('readCsvRows', () => {
  it('reads a spreadsheet file in its own delimiter, quoted line breaks and all', async () => {
    const { rows, delimiter } = await readCsvRows(
      'name;description\nt1;"multi\nline; text"\n'
    );

    expect(delimiter).toBe(';');
    expect(rows[1]).toEqual(['t1', 'multi\nline; text']);
  });

  it('does not read a file whose quote is never closed', async () => {
    await expect(
      readCsvRows('name,description\nt1,"opened\nt2,changed\n')
    ).rejects.toThrow();
  });
});

describe('readCsvUpload', () => {
  it('sends a file with an unclosed quote as read, for the server to refuse with its reason', async () => {
    const text = 'name,description\r\nt1,"opened\r\nt2,changed\r\n';

    const prepared = await readCsvUpload(text, undefined, EXPECTATIONS);

    expect(prepared.upload).toBeUndefined();
    expect(prepared.content).toContain('t2,changed');
  });

  it('sends a Windows-1252 file it cannot read in its own letters, not as replacement characters', async () => {
    // A German spreadsheet's "CSV" save, with text after a closing quote: name,description and
    // a,"Größe" (cm). The browser leaves the quote to the server, which reads it leniently.
    const bytes = new Uint8Array([
      ...Array.from('name,description\r\na,"Gr', (c) => c.charCodeAt(0)),
      0xf6,
      0xdf,
      ...Array.from('e" (cm)\r\n', (c) => c.charCodeAt(0)),
    ]);

    const prepared = await readCsvUpload(
      new TextDecoder('utf-8').decode(bytes),
      new Blob([bytes]),
      EXPECTATIONS
    );

    expect(prepared.upload).toBeUndefined();
    expect(prepared.content).toContain('Größe');
    expect(prepared.content).not.toContain('�');
  });
});
