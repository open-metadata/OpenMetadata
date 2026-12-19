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

import { APIRequestContext } from '@playwright/test';

export type CsvRecord = Record<string, string>;

export interface ParsedCsv {
  headers: string[];
  records: CsvRecord[];
}

export interface CsvImportOutcome {
  status: string;
  numberOfRowsProcessed: number;
  numberOfRowsPassed: number;
  numberOfRowsFailed: number;
  importResultsCsv: string;
}

const parseRows = (csv: string): string[][] => {
  const rows: string[][] = [];
  let row: string[] = [];
  let cell = '';
  let quoted = false;

  for (let i = 0; i < csv.length; i++) {
    const char = csv[i];
    if (quoted) {
      if (char === '"' && csv[i + 1] === '"') {
        cell += '"';
        i++;
      } else if (char === '"') {
        quoted = false;
      } else {
        cell += char;
      }
    } else if (char === '"') {
      quoted = true;
    } else if (char === ',') {
      row.push(cell);
      cell = '';
    } else if (char === '\n' || char === '\r') {
      if (char === '\r' && csv[i + 1] === '\n') {
        i++;
      }
      row.push(cell);
      rows.push(row);
      row = [];
      cell = '';
    } else {
      cell += char;
    }
  }
  if (cell !== '' || row.length > 0) {
    row.push(cell);
    rows.push(row);
  }

  return rows;
};

const escapeCell = (cell: string) =>
  /[",\r\n]/.test(cell) ? `"${cell.replace(/"/g, '""')}"` : cell;

const bare = (header: string) => header.replace(/\*$/, '');

/**
 * Reads a CSV into records keyed by header without the `*` that marks a required one. `headers` keeps the file's own
 * spelling, which the importer compares literally.
 */
export const parseCsv = (csv: string): ParsedCsv => {
  const [headerRow = [], ...dataRows] = parseRows(csv);
  const headers = headerRow;
  const records = dataRows
    .filter((cells) => cells.some((cell) => cell !== ''))
    .map((cells) =>
      Object.fromEntries(
        headers.map((header, index) => [bare(header), cells[index] ?? ''])
      )
    );

  return { headers, records };
};

/** Writes records under `headers`, so dropping a header drops that column from every row. */
export const serializeCsv = (headers: string[], records: CsvRecord[]) =>
  [
    headers.join(','),
    ...records.map((record) =>
      headers.map((header) => escapeCell(record[bare(header)] ?? '')).join(',')
    ),
  ].join('\n') + '\n';

export const exportGlossaryCsv = async (
  apiContext: APIRequestContext,
  glossaryName: string
) => {
  const response = await apiContext.get(
    `/api/v1/glossaries/name/${encodeURIComponent(glossaryName)}/export`
  );
  if (!response.ok()) {
    throw new Error(
      `Glossary export returned ${response.status()}: ${await response.text()}`
    );
  }

  return response.text();
};

export const importGlossaryCsv = async (
  apiContext: APIRequestContext,
  glossaryName: string,
  csv: string,
  dryRun = false
): Promise<CsvImportOutcome> => {
  const response = await apiContext.put(
    `/api/v1/glossaries/name/${encodeURIComponent(
      glossaryName
    )}/import?dryRun=${dryRun}`,
    { data: csv, headers: { 'Content-Type': 'text/plain' } }
  );
  if (!response.ok()) {
    throw new Error(
      `Glossary import returned ${response.status()}: ${await response.text()}`
    );
  }

  return response.json();
};

/** The `properties` cell grammar: `name:value` pairs joined by `;`, the values of one name by `|`. */
export const propertiesCell = (values: Record<string, string[]>) =>
  Object.entries(values)
    .map(([name, list]) => `${name}:${list.join('|')}`)
    .join(';');

/** Fails with the import's own per-row report, which `numberOfRowsFailed` alone does not carry. */
export const expectCleanImport = (outcome: CsvImportOutcome) => {
  if (outcome.numberOfRowsFailed !== 0) {
    throw new Error(
      `${outcome.numberOfRowsFailed} rows failed to import: ${JSON.stringify(
        outcome
      )}`
    );
  }
};
