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

/*
 * Prepares an uploaded CSV in the browser before anything is sent: decodes it, finds the header row,
 * renames spreadsheet-style headers ("Entity Type", "FQN") to the ones the import expects, and
 * reports per-row problems straight away. Column order and unknown columns are left alone — the
 * server maps the file onto the importer's real layout and keeps stored values for missing
 * columns — so nothing the user uploaded is dropped here.
 */

import { parse } from 'papaparse';

export type CsvEncoding = 'utf-8' | 'windows-1252';

export type CsvUploadNote =
  | { kind: 'encoding'; encoding: CsvEncoding }
  | { kind: 'repaired-text'; count: number }
  | { kind: 'delimiter'; delimiter: string }
  | { kind: 'skipped-header-rows'; count: number }
  | { kind: 'renamed-headers'; renames: Array<{ from: string; to: string }> }
  | { kind: 'blank-rows'; count: number }
  | { kind: 'columns-kept'; headers: string[] }
  | { kind: 'columns-ignored'; headers: string[] }
  | { kind: 'missing-required-columns'; headers: string[] };

export type CsvUploadIssue =
  | { kind: 'required'; row: number; column: string }
  | { kind: 'outside-target'; row: number; fqn: string; target: string }
  | { kind: 'duplicate'; row: number; fqn: string };

export interface NormalizedCsvUpload {
  csv: string;
  rowCount: number;
  notes: CsvUploadNote[];
  issues: CsvUploadIssue[];
  issueRowCount: number;
}

export interface CsvUploadExpectations {
  /** Header names the import expects, required ones suffixed with "*". */
  expectedHeaders: string[];
  requiredHeaders: string[];
  /** The entity being imported into; rows naming an FQN must sit below it. */
  targetFqn?: string;
}

/** What an import expects, from its CSV documentation: header names with "*" on required ones. */
export const getCsvUploadExpectations = (
  documentation:
    | { headers?: Array<{ name: string; required?: boolean }> }
    | undefined,
  targetFqn?: string
): CsvUploadExpectations => {
  const headers = documentation?.headers ?? [];

  return {
    expectedHeaders: headers.map((header) =>
      header.required ? `${header.name}*` : header.name
    ),
    requiredHeaders: headers
      .filter((header) => Boolean(header.required))
      .map((header) => header.name),
    targetFqn,
  };
};

const HEADER_SEARCH_ROWS = 5;
const MAX_REPORTED_ISSUES = 200;
const ABSENT = -1;

const HEADER_ALIASES: Record<string, string> = {
  fqn: 'fullyqualifiedname',
  qualifiedname: 'fullyqualifiedname',
  glossaryterm: 'glossaryterms',
  certificationtag: 'certification',
};

export const normalizeHeaderName = (header = ''): string =>
  header.toLowerCase().replace(/[^a-z0-9]/g, '');

const singular = (header: string) =>
  header.endsWith('s') ? header.slice(0, -1) : header;

/**
 * An expected header, whole and after its last '.': "column.description" is also
 * "description". A required header, marked "*", has no shorter form, so another
 * layout's file ("name" in a schema export) is not read as this one.
 */
interface ExpectedHeader {
  whole: string;
  unprefixed: string;
}

const toExpectedHeader = (header: string): ExpectedHeader => {
  const name = header.trim();
  const whole = normalizeHeaderName(name);

  return {
    whole,
    unprefixed: name.endsWith('*')
      ? whole
      : normalizeHeaderName(name.slice(name.lastIndexOf('.') + 1)),
  };
};

type HeaderComparison = (uploaded: string, expected: ExpectedHeader) => boolean;

// Tried in order, so an exact match always wins over a looser one for the same column.
const HEADER_COMPARISONS: HeaderComparison[] = [
  (uploaded, { whole }) => uploaded !== '' && uploaded === whole,
  (uploaded, { whole }) => HEADER_ALIASES[uploaded] === whole,
  (uploaded, { whole }) =>
    uploaded !== '' && singular(uploaded) === singular(whole),
  (uploaded, { whole, unprefixed }) =>
    uploaded !== '' &&
    unprefixed !== whole &&
    singular(uploaded) === singular(unprefixed),
];

/** For each expected header, the uploaded column holding it, or -1. */
export const matchHeaderRow = (
  row: string[],
  expectedHeaders: string[]
): number[] => {
  const uploaded = row.map(normalizeHeaderName);
  const expected = expectedHeaders.map(toExpectedHeader);
  const columns = expected.map(() => ABSENT);
  const used = new Set<number>();

  HEADER_COMPARISONS.forEach((comparison) => {
    expected.forEach((expectedHeader, expectedIndex) => {
      if (columns[expectedIndex] !== ABSENT) {
        return;
      }
      const source = uploaded.findIndex(
        (header, index) =>
          !used.has(index) && comparison(header, expectedHeader)
      );
      if (source !== ABSENT) {
        columns[expectedIndex] = source;
        used.add(source);
      }
    });
  });

  return columns;
};

/** The best-matching of the first rows, so a generated "Column1..N" row above it is skipped. */
export const findHeaderRow = (
  rows: string[][],
  expectedHeaders: string[]
): { index: number; columns: number[] } => {
  let best = { index: ABSENT, columns: expectedHeaders.map(() => ABSENT) };
  let bestScore = 0;
  rows.slice(0, HEADER_SEARCH_ROWS).forEach((row, index) => {
    const columns = matchHeaderRow(row, expectedHeaders);
    const score = columns.filter((column) => column !== ABSENT).length;
    if (score > bestScore) {
      bestScore = score;
      best = { index, columns };
    }
  });

  return best;
};

/** UTF-8 when the bytes are valid UTF-8, else Windows-1252 — what Excel writes outside Unicode. */
export const decodeCsvBytes = (
  bytes: ArrayBuffer
): { text: string; encoding: CsvEncoding } => {
  try {
    return {
      text: new TextDecoder('utf-8', { fatal: true }).decode(bytes),
      encoding: 'utf-8',
    };
  } catch {
    return {
      text: new TextDecoder('windows-1252').decode(bytes),
      encoding: 'windows-1252',
    };
  }
};

// Windows-1252 bytes 0x80-0x9F, which map to these characters rather than to U+0080-U+009F.
const CP1252_EXTRA: Record<string, number> = {
  '€': 0x80,
  '‚': 0x82,
  ƒ: 0x83,
  '„': 0x84,
  '…': 0x85,
  '†': 0x86,
  '‡': 0x87,
  ˆ: 0x88,
  '‰': 0x89,
  Š: 0x8a,
  '‹': 0x8b,
  Œ: 0x8c,
  Ž: 0x8e,
  '‘': 0x91,
  '’': 0x92,
  '“': 0x93,
  '”': 0x94,
  '•': 0x95,
  '–': 0x96,
  '—': 0x97,
  '˜': 0x98,
  '™': 0x99,
  š: 0x9a,
  '›': 0x9b,
  œ: 0x9c,
  ž: 0x9e,
  Ÿ: 0x9f,
};
const NOT_CP1252 = -1;
// Â, Ã and â: the Windows-1252 reading of the lead bytes C2, C3 and E2.
const MOJIBAKE_LEAD = /[\u00C2\u00C3\u00E2]/;

const cp1252Byte = (character: string): number => {
  const code = character.codePointAt(0) ?? 0;
  if (code < 0x80 || (code >= 0xa0 && code <= 0xff)) {
    return code;
  }

  return CP1252_EXTRA[character] ?? NOT_CP1252;
};

const isContinuation = (byte: number | undefined) =>
  byte !== undefined && byte >= 0x80 && byte <= 0xbf;

const isLatin1Lead = (byte: number | undefined) =>
  byte === 0xc2 || byte === 0xc3;

const isPunctuationLead = (
  lead: number | undefined,
  second: number | undefined
) => lead === 0xe2 && (second === 0x80 || second === 0x82);

/**
 * Bytes in the double-encoded sequence starting here, or 0. Only the shapes double encoding leaves
 * are taken: a Latin-1 letter or sign (C2 or C3, then a continuation byte) and a punctuation mark
 * or currency sign (E2 80 or E2 82, then a continuation byte). Other runs that happen to be valid
 * UTF-8, such as "é »" (with a no-break space) or "ß“", are real text.
 */
const doubleEncodedLength = (bytes: number[], index: number) => {
  const [lead, second, third] = bytes.slice(index, index + 3);
  if (isLatin1Lead(lead) && isContinuation(second)) {
    return 2;
  }

  return isPunctuationLead(lead, second) && isContinuation(third) ? 3 : 0;
};

/**
 * Undoes UTF-8 that was read as Windows-1252 and saved again ("prÃ¤ferenz" for "präferenz"), as
 * happens when a UTF-8 CSV is opened in Excel.
 */
export const repairMojibake = (value: string): string => {
  if (!MOJIBAKE_LEAD.test(value)) {
    return value;
  }
  const characters = Array.from(value);
  const bytes = characters.map(cp1252Byte);
  const decoder = new TextDecoder('utf-8', { fatal: true });
  let repaired = '';
  let index = 0;
  while (index < characters.length) {
    const length = doubleEncodedLength(bytes, index);
    if (length > 0) {
      repaired += decoder.decode(
        new Uint8Array(bytes.slice(index, index + length))
      );
      index += length;
    } else {
      repaired += characters[index];
      index++;
    }
  }

  return repaired;
};

const isBlankRow = (row: string[]) => row.every((cell) => cell.trim() === '');

const quoteCell = (cell: string) =>
  /[",\r\n]/.test(cell) || /^\s|\s$/.test(cell)
    ? `"${cell.replace(/"/g, '""')}"`
    : cell;

const DELIMITER_CANDIDATES = [',', ';', '\t', '|'];
const RECORDS_SAMPLED = 20;

/** Fields per complete record of the first records, skipping quoted text (line breaks included). */
const fieldCounts = (text: string, delimiter: string): number[] => {
  const counts: number[] = [];
  let quoted = false;
  let fields = 1;
  for (let i = 0; i < text.length && counts.length < RECORDS_SAMPLED; i++) {
    const character = text[i];
    if (character === '"') {
      quoted = !quoted;
    } else if (!quoted && character === delimiter) {
      fields++;
    } else if (!quoted && character === '\n') {
      counts.push(fields);
      fields = 1;
    }
  }

  return counts.length ? counts : [fields];
};

const mostCommon = (counts: number[]) => {
  const frequency = new Map<number, number>();
  counts.forEach((count) =>
    frequency.set(count, (frequency.get(count) ?? 0) + 1)
  );
  let best = 1;
  let highest = 0;
  frequency.forEach((times, count) => {
    if (times > highest || (times === highest && count > best)) {
      best = count;
      highest = times;
    }
  });

  return best;
};

/**
 * The delimiter that splits the most of the first records into the same number of fields (more
 * than one), as the server picks it. DuckDB's sniffer reads a narrow "FQN;Description" file as one
 * comma-separated column, so the choice is made here.
 */
export const detectCsvDelimiter = (text: string): string => {
  let best = ',';
  let bestScore = 0;
  let bestFields = 1;
  DELIMITER_CANDIDATES.forEach((candidate) => {
    const counts = fieldCounts(text, candidate);
    const fields = mostCommon(counts);
    const score =
      fields > 1 ? counts.filter((count) => count === fields).length : 0;
    if (
      score > bestScore ||
      (score === bestScore && score > 0 && fields > bestFields)
    ) {
      best = candidate;
      bestScore = score;
      bestFields = fields;
    }
  });

  return best;
};

/**
 * The number of values in the file's widest record, or 0 when its quotes do not parse. DuckDB sizes
 * its table from the records it samples and, read leniently, drops what a wider record holds past
 * that width, as the server's reader does.
 */
export const widestCsvRecord = (text: string, delimiter: string): number => {
  let widest = 0;
  let malformed = false;
  parse<string[]>(text, {
    delimiter,
    skipEmptyLines: false,
    step: ({ data, errors }, parser) => {
      if (errors.length > 0) {
        malformed = true;
        parser.abort();
      }
      widest = Math.max(widest, data.length);
    },
  });

  return malformed ? 0 : widest;
};

/** The read_csv options that give DuckDB the file's width rather than letting it sample one. */
/** The most values a record may have, as on the server (DuckDbCsv.MAX_COLUMNS). */
export const MAX_CSV_COLUMNS = 4096;

/**
 * Whether a record has more values than any import reads. It counts separators as it scans,
 * holding no record, so a file of separators alone cannot exhaust the page's memory; such a file
 * is sent as read, and the server refuses it with its reason. Quotes count as the server and
 * papaparse read them: one opens a quoted value only as its first character, and inside one a
 * doubled quote is a quote.
 */
interface CsvWidthScan {
  quoted: boolean;
  atValueStart: boolean;
  values: number;
}

// Inside a quoted value: a doubled quote is a quote, a single one closes it. Returns the
// characters read.
const scanQuotedCharacter = (
  scan: CsvWidthScan,
  text: string,
  index: number
): number => {
  const doubled = text[index] === '"' && text[index + 1] === '"';
  if (text[index] === '"' && !doubled) {
    scan.quoted = false;
  }

  return doubled ? 2 : 1;
};

const scanUnquotedCharacter = (
  scan: CsvWidthScan,
  character: string,
  delimiter: string
) => {
  if (character === '"' && scan.atValueStart) {
    scan.quoted = true;
    scan.atValueStart = false;
  } else if (character === delimiter) {
    scan.values++;
    scan.atValueStart = true;
  } else if (character === '\n' || character === '\r') {
    scan.values = 1;
    scan.atValueStart = true;
  } else {
    scan.atValueStart = false;
  }
};

export const exceedsCsvColumnLimit = (
  text: string,
  delimiter: string
): boolean => {
  const scan: CsvWidthScan = { quoted: false, atValueStart: true, values: 1 };
  let index = 0;
  while (index < text.length && scan.values <= MAX_CSV_COLUMNS) {
    if (scan.quoted) {
      index += scanQuotedCharacter(scan, text, index);
    } else {
      scanUnquotedCharacter(scan, text[index], delimiter);
      index++;
    }
  }

  return scan.values > MAX_CSV_COLUMNS;
};

export const duckDbColumnsOption = (width: number): string => {
  if (width <= 0) {
    return '';
  }
  const columns = Array.from(
    { length: width },
    (_value, index) => `'column${index}': 'VARCHAR'`
  ).join(', ');

  // With the delimiter, quote and width given, nothing is left to detect, and the sniffer would
  // refuse a width that only a few records have.
  return `, auto_detect=false, columns={${columns}}`;
};

export const toCsv = (rows: string[][]): string =>
  rows.map((row) => row.map(quoteCell).join(',')).join('\n') + '\n';

const trimTrailingEmptyColumns = (header: string[]): number => {
  let width = header.length;
  while (width > 1 && header[width - 1].trim() === '') {
    width--;
  }

  return width;
};

interface RowContext {
  requiredColumns: Array<{ column: number; header: string }>;
  fqnColumn: number;
  typeColumn: number;
  targetFqn?: string;
}

const rowIssues = (
  row: string[],
  rowNumber: number,
  context: RowContext,
  seenKeys: Set<string>
): CsvUploadIssue[] => {
  const issues: CsvUploadIssue[] = context.requiredColumns
    .filter(({ column }) => (row[column] ?? '').trim() === '')
    .map(({ header }) => ({
      kind: 'required',
      row: rowNumber,
      column: header,
    }));
  const fqn = context.fqnColumn === ABSENT ? '' : row[context.fqnColumn] ?? '';
  if (fqn && context.targetFqn) {
    const inside =
      fqn === context.targetFqn || fqn.startsWith(`${context.targetFqn}.`);
    if (!inside) {
      issues.push({
        kind: 'outside-target',
        row: rowNumber,
        fqn,
        target: context.targetFqn,
      });
    }
  }
  if (fqn) {
    const key = `${row[context.typeColumn] ?? ''}\u0000${fqn}`;
    if (seenKeys.has(key)) {
      issues.push({ kind: 'duplicate', row: rowNumber, fqn });
    }
    seenKeys.add(key);
  }

  return issues;
};

const headerNotes = (
  header: string[],
  columns: number[],
  expectations: CsvUploadExpectations,
  body: { rows: string[][]; width: number }
): { renamedHeader: string[]; notes: CsvUploadNote[] } => {
  const renamedHeader = [...header];
  const renames: Array<{ from: string; to: string }> = [];
  columns.forEach((source, expectedIndex) => {
    const expected = expectations.expectedHeaders[expectedIndex];
    if (source !== ABSENT && header[source] !== expected) {
      renames.push({ from: header[source], to: expected });
      renamedHeader[source] = expected;
    }
  });
  const absent = expectations.expectedHeaders.filter(
    (_header, index) => columns[index] === ABSENT
  );
  // With a fullyQualifiedName column, rows are matched on it and every missing column, required
  // or not, is filled from the stored asset; without one, required columns must be in the file.
  const hasFqnColumn = expectations.expectedHeaders.some(
    (name, index) =>
      normalizeHeaderName(name) === 'fullyqualifiedname' &&
      columns[index] !== ABSENT
  );
  const requiredNames = new Set(
    hasFqnColumn ? [] : expectations.requiredHeaders.map(normalizeHeaderName)
  );
  const missingRequired = absent.filter((name) =>
    requiredNames.has(normalizeHeaderName(name))
  );
  const kept = absent.filter(
    (name) => !requiredNames.has(normalizeHeaderName(name))
  );
  const claimed = new Set(columns);
  // A column whose header a spreadsheet lost still carries values the server cannot place.
  const unnamedWithValues = header
    .map((name, index) => ({ name, index }))
    .filter(
      ({ name, index }) =>
        index < body.width &&
        name.trim() === '' &&
        body.rows.some((row) => (row[index] ?? '').trim() !== '')
    )
    .map(({ index }) => `column ${index + 1} (no header)`);
  const ignored = [
    ...header.filter(
      (name, index) => name.trim() !== '' && !claimed.has(index)
    ),
    ...unnamedWithValues,
  ];
  const notes: CsvUploadNote[] = [];
  if (renames.length) {
    notes.push({ kind: 'renamed-headers', renames });
  }
  if (kept.length) {
    notes.push({ kind: 'columns-kept', headers: kept });
  }
  if (ignored.length) {
    notes.push({ kind: 'columns-ignored', headers: ignored });
  }
  if (missingRequired.length) {
    notes.push({ kind: 'missing-required-columns', headers: missingRequired });
  }

  return { renamedHeader, notes };
};

const rowContext = (
  columns: number[],
  expectations: CsvUploadExpectations
): RowContext => {
  const normalized = expectations.expectedHeaders.map(normalizeHeaderName);
  const required = new Set(
    expectations.requiredHeaders.map(normalizeHeaderName)
  );

  return {
    requiredColumns: normalized
      .map((name, index) => ({
        column: columns[index],
        header: expectations.expectedHeaders[index],
        name,
      }))
      .filter(({ column, name }) => column !== ABSENT && required.has(name))
      .map(({ column, header }) => ({ column, header })),
    fqnColumn: columns[normalized.indexOf('fullyqualifiedname')] ?? ABSENT,
    typeColumn: columns[normalized.indexOf('entitytype')] ?? ABSENT,
    targetFqn: expectations.targetFqn,
  };
};

/**
 * Builds the CSV to send from rows read in any delimiter: the header row found, its recognisable
 * names renamed, blank rows dropped, everything else kept in place.
 */
export const normalizeCsvUpload = (
  rawRows: string[][],
  expectations: CsvUploadExpectations,
  source: { delimiter: string; encoding: CsvEncoding }
): NormalizedCsvUpload => {
  const notes: CsvUploadNote[] = [];
  if (source.encoding !== 'utf-8') {
    notes.push({ kind: 'encoding', encoding: source.encoding });
  }
  if (source.delimiter !== ',') {
    notes.push({ kind: 'delimiter', delimiter: source.delimiter });
  }
  let repairedCells = 0;
  const rows = rawRows.map((row) =>
    row.map((cell) => {
      const repaired = repairMojibake(cell);
      repairedCells += repaired === cell ? 0 : 1;

      return repaired;
    })
  );
  if (repairedCells > 0) {
    notes.push({ kind: 'repaired-text', count: repairedCells });
  }
  const { index, columns } = findHeaderRow(rows, expectations.expectedHeaders);
  const headerIndex = Math.max(index, 0);
  if (headerIndex > 0) {
    notes.push({ kind: 'skipped-header-rows', count: headerIndex });
  }
  const header = rows[headerIndex] ?? [];
  const width = trimTrailingEmptyColumns(header);
  const body = rows.slice(headerIndex + 1);
  const matched =
    index === ABSENT
      ? { renamedHeader: header, notes: [] }
      : headerNotes(header, columns, expectations, { rows: body, width });
  notes.push(...matched.notes);

  const dataRows = body.filter((row) => !isBlankRow(row));
  if (body.length > dataRows.length) {
    notes.push({ kind: 'blank-rows', count: body.length - dataRows.length });
  }

  const context = rowContext(columns, expectations);
  const seenKeys = new Set<string>();
  const issues: CsvUploadIssue[] = [];
  let issueRowCount = 0;
  dataRows.forEach((row, rowIndex) => {
    const found = rowIssues(row, rowIndex + 1, context, seenKeys);
    if (found.length) {
      issueRowCount++;
      issues.push(...found.slice(0, MAX_REPORTED_ISSUES - issues.length));
    }
  });

  // Empty cells past the last header (a spreadsheet's trailing separators) are trimmed; a row
  // with real values there is kept whole, so the server reports it rather than losing them.
  const fit = (row: string[]) =>
    row.slice(width).every((cell) => cell.trim() === '')
      ? Array.from({ length: width }, (_cell, column) => row[column] ?? '')
      : row;

  return {
    csv: toCsv([fit(matched.renamedHeader), ...dataRows.map(fit)]),
    rowCount: dataRows.length,
    notes,
    issues,
    issueRowCount,
  };
};

type Translate = (key: string, options?: Record<string, unknown>) => string;

const delimiterLabel = (delimiter: string) =>
  delimiter === '\t' ? 'TAB' : delimiter;

export const getCsvUploadNoteText = (
  note: CsvUploadNote,
  t: Translate
): string => {
  switch (note.kind) {
    case 'encoding':
      return t('message.csv-upload-read-as-encoding', {
        encoding: note.encoding,
      });
    case 'repaired-text':
      return t('message.csv-upload-repaired-text', { count: note.count });
    case 'delimiter':
      return t('message.csv-upload-converted-delimiter', {
        delimiter: delimiterLabel(note.delimiter),
      });
    case 'skipped-header-rows':
      return t('message.csv-upload-skipped-header-rows', {
        count: note.count,
      });
    case 'renamed-headers':
      return t('message.csv-upload-renamed-headers', {
        renames: note.renames
          .map(({ from, to }) => `${from} → ${to}`)
          .join(', '),
      });
    case 'blank-rows':
      return t('message.csv-upload-removed-blank-rows', { count: note.count });
    case 'columns-kept':
      return t('message.csv-upload-columns-kept', {
        columns: note.headers.join(', '),
      });
    case 'columns-ignored':
      return t('message.csv-upload-columns-ignored', {
        columns: note.headers.join(', '),
      });
    case 'missing-required-columns':
      return t('message.csv-upload-missing-required-columns', {
        columns: note.headers.join(', '),
      });
  }
};

export const getCsvUploadIssueText = (
  issue: CsvUploadIssue,
  t: Translate
): string => {
  switch (issue.kind) {
    case 'required':
      return t('message.csv-upload-issue-required', {
        row: issue.row,
        column: issue.column,
      });
    case 'outside-target':
      return t('message.csv-upload-issue-outside-target', {
        row: issue.row,
        fqn: issue.fqn,
        target: issue.target,
      });
    case 'duplicate':
      return t('message.csv-upload-issue-duplicate', {
        row: issue.row,
        fqn: issue.fqn,
      });
  }
};
