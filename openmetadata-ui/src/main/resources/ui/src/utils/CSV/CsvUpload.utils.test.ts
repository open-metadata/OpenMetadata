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
import { TextDecoder as NodeTextDecoder } from 'util';
import {
  decodeCsvBytes,
  detectCsvDelimiter,
  duckDbColumnsOption,
  exceedsCsvColumnLimit,
  findHeaderRow,
  getCsvUploadIssueText,
  getCsvUploadNoteText,
  MAX_CSV_COLUMNS,
  normalizeCsvUpload,
  repairMojibake,
  toCsv,
  widestCsvRecord,
} from './CsvUpload.utils';

const EXPECTATIONS = {
  expectedHeaders: [
    'name*',
    'displayName',
    'description',
    'owner',
    'entityType*',
    'fullyQualifiedName',
    'column.dataType',
  ],
  requiredHeaders: ['name', 'entityType'],
  targetFqn: 'erp_svc',
};

// As a German Excel saves it: a generated header row, renamed headers, trailing separators.
const SPREADSHEET_ROWS = [
  ['Column1', 'Column2', 'Column3', 'Column4', 'Column5', ''],
  ['Entity Type', 'FQN', 'Name', 'Display Name', 'Service Name', ''],
  ['column', 'erp_svc.db.s.t.A_BEZ', 'A_BEZ', 'Bezugsquelle', 'x', ''],
  ['', '', '', '', '', ''],
  ['column', 'other_service.db.s.t.B', 'B', '', 'x', ''],
  ['column', 'erp_svc.db.s.t.A_BEZ', '', 'Doppelt', 'x', ''],
];

describe('CsvUpload utils', () => {
  beforeAll(() => {
    // jsdom has no TextDecoder; Node's implements the same WHATWG API.
    global.TextDecoder ??= NodeTextDecoder as unknown as typeof TextDecoder;
  });

  it('finds the header below a generated Column1..N row', () => {
    const { index, columns } = findHeaderRow(
      SPREADSHEET_ROWS,
      EXPECTATIONS.expectedHeaders
    );

    expect(index).toBe(1);
    expect(columns).toEqual([2, 3, -1, -1, 0, 1, -1]);
  });

  it('renames recognisable headers, drops blank rows and keeps unknown columns in place', () => {
    const upload = normalizeCsvUpload(SPREADSHEET_ROWS, EXPECTATIONS, {
      delimiter: ';',
      encoding: 'windows-1252',
    });

    expect(upload.csv.split('\n')[0]).toBe(
      'entityType*,fullyQualifiedName,name*,displayName,Service Name'
    );
    expect(upload.rowCount).toBe(3);
    expect(upload.notes.map((note) => note.kind)).toEqual([
      'encoding',
      'delimiter',
      'skipped-header-rows',
      'renamed-headers',
      'columns-kept',
      'columns-ignored',
      'blank-rows',
    ]);
    expect(upload.notes).toContainEqual({
      kind: 'columns-kept',
      headers: ['description', 'owner', 'column.dataType'],
    });
    expect(upload.notes).toContainEqual({
      kind: 'columns-ignored',
      headers: ['Service Name'],
    });
  });

  it('matches a prefixed header given without its prefix, as the server does', () => {
    const { columns } = findHeaderRow(
      [['FQN', 'Data Type', 'Notes']],
      EXPECTATIONS.expectedHeaders
    );

    expect(columns).toEqual([-1, -1, -1, -1, -1, 0, 1]);
  });

  it('reports rows that will fail without blocking the others', () => {
    const upload = normalizeCsvUpload(SPREADSHEET_ROWS, EXPECTATIONS, {
      delimiter: ';',
      encoding: 'utf-8',
    });

    expect(upload.issueRowCount).toBe(2);
    expect(upload.issues).toEqual([
      {
        kind: 'outside-target',
        row: 2,
        fqn: 'other_service.db.s.t.B',
        target: 'erp_svc',
      },
      { kind: 'required', row: 3, column: 'name*' },
      { kind: 'duplicate', row: 3, fqn: 'erp_svc.db.s.t.A_BEZ' },
    ]);
  });

  it('keeps a row whose extra cells hold values, so the server can report it', () => {
    const upload = normalizeCsvUpload(
      [
        ['name*', 'entityType*'],
        ['a', 'table', 'stray'],
      ],
      { expectedHeaders: ['name*', 'entityType*'], requiredHeaders: [] },
      { delimiter: ',', encoding: 'utf-8' }
    );

    expect(upload.csv).toBe('name*,entityType*\na,table,stray\n');
  });

  it('flags required columns missing from the file', () => {
    const upload = normalizeCsvUpload(
      [
        ['Name', 'Description'],
        ['a', 'b'],
      ],
      EXPECTATIONS,
      { delimiter: ',', encoding: 'utf-8' }
    );

    expect(upload.notes).toContainEqual({
      kind: 'missing-required-columns',
      headers: ['entityType*'],
    });
  });

  it('detects the delimiter of a narrow semicolon file, as the server does', () => {
    expect(
      detectCsvDelimiter(
        'Description;FQN\nNeue Beschreibung;a.b\n"multi\nline, comma";a.c\n'
      )
    ).toBe(';');
    expect(detectCsvDelimiter('name*,description\r\nt,"a; b"\r\n')).toBe(',');
    expect(detectCsvDelimiter('name\tdescription\na\tb\n')).toBe('\t');
    expect(detectCsvDelimiter('fullyQualifiedName\na.b\n')).toBe(',');
  });

  it('counts a wide record past the rows DuckDB samples', () => {
    // DuckDB sizes a lenient read from its first 20,480 rows and drops what later rows hold past
    // that width.
    const narrow = Array.from({ length: 25_000 }, (_row, i) => `t${i};d`);
    const text = [
      'name;description',
      ...narrow,
      't;d;unquoted; value',
      '',
    ].join('\n');

    expect(widestCsvRecord(text, ';')).toBe(4);
  });

  it('does not count delimiters or line breaks inside quotes', () => {
    expect(widestCsvRecord('a,b\n"x, y","multi\nline, z"\n', ',')).toBe(2);
  });

  it('leaves the width to DuckDB when the quotes do not parse', () => {
    expect(widestCsvRecord('a,b\n"open,b\n', ',')).toBe(0);
    expect(duckDbColumnsOption(0)).toBe('');
  });

  it('names every column of the width for DuckDB', () => {
    expect(duckDbColumnsOption(3)).toBe(
      ", auto_detect=false, columns={'column0': 'VARCHAR', 'column1': 'VARCHAR', 'column2': 'VARCHAR'}"
    );
  });

  it('does not ask for required columns when rows are matched on their fully qualified name', () => {
    const upload = normalizeCsvUpload(
      [
        ['Description', 'FQN'],
        ['Neu', 'erp_svc.db.s.t.A'],
      ],
      EXPECTATIONS,
      { delimiter: ';', encoding: 'utf-8' }
    );

    expect(upload.notes.map((note) => note.kind)).not.toContain(
      'missing-required-columns'
    );
    expect(upload.notes).toContainEqual({
      kind: 'columns-kept',
      headers: [
        'name*',
        'displayName',
        'owner',
        'entityType*',
        'column.dataType',
      ],
    });
    expect(upload.issueRowCount).toBe(0);
  });

  it('repairs UTF-8 that a spreadsheet read as Windows-1252, and nothing else', () => {
    expect(repairMojibake('profil_report_prÃ¤ferenzkalkulation')).toBe(
      'profil_report_präferenzkalkulation'
    );
    expect(repairMojibake('GrÃ¶ÃŸe')).toBe('Größe');
    expect(repairMojibake('itâ€™s')).toBe('it’s');
    expect(repairMojibake('Größe and Ãx')).toBe('Größe and Ãx');
    expect(repairMojibake('plain text')).toBe('plain text');
    expect(repairMojibake('â€žZitatâ€œ')).toBe('„Zitat“');
    expect(repairMojibake('10 â‚¬ at 20 Â°C')).toBe('10 € at 20 °C');
  });

  it('leaves real text that only looks like UTF-8 bytes alone', () => {
    // é + no-break space + » and ß + “ are valid UTF-8 sequences when read as Windows-1252 bytes.
    for (const text of [
      '« Clé\u00A0»',
      '„Gruß“',
      'Café, naïve façade',
      'Straße\u00A0“Mitte”',
      'Ångström ±0,5 µm',
    ]) {
      expect(repairMojibake(text)).toBe(text);
    }
  });

  it('reports repaired cells as a note', () => {
    const upload = normalizeCsvUpload(
      [
        ['FQN', 'Description'],
        ['erp_svc.db.s.prÃ¤ferenz.a', 'Wird soweit ich weiß nicht genutzt'],
      ],
      EXPECTATIONS,
      { delimiter: ';', encoding: 'windows-1252' }
    );

    expect(upload.csv).toContain('erp_svc.db.s.präferenz.a');
    expect(upload.csv).toContain('weiß');
    expect(upload.notes).toContainEqual({ kind: 'repaired-text', count: 1 });
  });

  it('decodes Windows-1252 when the bytes are not valid UTF-8', () => {
    const latin = new Uint8Array([0x53, 0x74, 0x72, 0x61, 0xdf, 0x65]).buffer; // "Straße"
    const utf8 = new Uint8Array([0x53, 0x74, 0x72, 0x61, 0xc3, 0x9f, 0x65])
      .buffer;

    expect(decodeCsvBytes(latin)).toEqual({
      text: 'Straße',
      encoding: 'windows-1252',
    });
    expect(decodeCsvBytes(utf8)).toEqual({ text: 'Straße', encoding: 'utf-8' });
  });

  it('quotes cells that need it', () => {
    expect(toCsv([['a,b', 'say "hi"', ' x', 'plain']])).toBe(
      '"a,b","say ""hi"""," x",plain\n'
    );
  });

  it('does not read a required header from its unprefixed form', () => {
    const { columns } = findHeaderRow(
      [['name*', 'description', 'column.dataType', 'entityType*']],
      ['column.name*', 'column.description', 'column.dataType*']
    );

    expect(columns).toEqual([-1, 1, 2]);
  });

  it('stops counting a record past the widest any import reads', () => {
    expect(
      exceedsCsvColumnLimit(`name*\n${','.repeat(MAX_CSV_COLUMNS)}\n`, ',')
    ).toBe(true);
    expect(
      exceedsCsvColumnLimit(`a,b\n"${','.repeat(MAX_CSV_COLUMNS)}",c\n`, ',')
    ).toBe(false);
    // A quote inside an unquoted value is a character, not the start of a quoted one.
    expect(
      exceedsCsvColumnLimit(`name*\nx"${','.repeat(MAX_CSV_COLUMNS)}\n`, ',')
    ).toBe(true);
  });

  it('names a column whose header is blank but holds values', () => {
    const upload = normalizeCsvUpload(
      [
        ['FQN', '', 'Description'],
        ['erp_svc.db.s.t.A', 'lost edit', 'x'],
      ],
      EXPECTATIONS,
      { delimiter: ',', encoding: 'utf-8' }
    );

    expect(upload.notes).toContainEqual({
      kind: 'columns-ignored',
      headers: ['column 2 (no header)'],
    });
  });

  it('describes notes and issues through translation keys', () => {
    const t = jest.fn(
      (key: string, options?: Record<string, unknown>) =>
        `${key}:${JSON.stringify(options)}`
    );

    expect(
      getCsvUploadNoteText({ kind: 'delimiter', delimiter: '\t' }, t)
    ).toBe('message.csv-upload-converted-delimiter:{"delimiter":"TAB"}');
    expect(
      getCsvUploadIssueText({ kind: 'required', row: 4, column: 'name*' }, t)
    ).toBe('message.csv-upload-issue-required:{"row":4,"column":"name*"}');
    expect(
      getCsvUploadNoteText({ kind: 'columns-ignored', headers: ['Notes'] }, t)
    ).toBe('message.csv-upload-columns-ignored:{"columns":"Notes"}');
  });
});
