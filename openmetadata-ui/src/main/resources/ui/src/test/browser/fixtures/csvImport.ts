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
import { http, HttpResponse } from 'msw';
import { parse, unparse } from 'papaparse';
import {
  CSVImportResult,
  Status,
} from '../../../generated/type/csvImportResult';
import { worker } from '../msw';

/** The detail EntityCsv writes for each row it imports. */
export const ENTITY_CREATED = 'Entity created';
export const ENTITY_UPDATED = 'Entity updated';

/** The recursive header EntityCsv exports for a service, database or schema. */
export const RECURSIVE_HEADER = [
  'name*',
  'displayName',
  'description',
  'owner',
  'tags',
  'glossaryTerms',
  'tiers',
  'certification',
  'retentionPeriod',
  'sourceUrl',
  'domains',
  'extension',
  'entityType*',
  'fullyQualifiedName',
  'column.dataTypeDisplay',
  'column.dataType',
  'column.arrayDataType',
  'column.dataLength',
  'storedProcedure.code',
  'storedProcedure.language',
];

/** The header a table's column export carries. */
export const TABLE_HEADER = [
  'column.name*',
  'column.displayName',
  'column.description',
  'column.dataTypeDisplay',
  'column.dataType*',
  'column.arrayDataType',
  'column.dataLength',
  'column.tags',
  'column.glossaryTerms',
];

/** `GET /csv/documentation/{type}`: one entry per header, `*` dropped. */
const documentationOf = (header: string[]) => ({
  summary: 'CSV columns',
  headers: header.map((name) => ({
    name: name.replace(/\*/g, ''),
    required: name.endsWith('*'),
    description: name,
    examples: [],
  })),
});

export const csvOf = (header: string[], rows: string[][] = []) =>
  unparse([header, ...rows], { newline: '\n' });

/** One `PUT …/importAsync` as the page sent it. */
export interface ImportRequest {
  path: string;
  dryRun: boolean;
  recursive: boolean;
  csv: string;
  /** The body parsed: the header, then one record per row. */
  rows: string[][];
}

/** What the server reports for one submitted row. */
export type RowDetail = (row: Record<string, string>) => string;

/**
 * EntityCsv's result for a CSV every row of which passes: the same rows with
 * `status,details` in front, and the counts.
 */
export const importResultOf = (
  request: ImportRequest,
  detail: RowDetail
): CSVImportResult => {
  const [header, ...rows] = request.rows;
  const results = rows.map((row) => [
    Status.Success,
    detail(Object.fromEntries(header.map((name, i) => [name, row[i]]))),
    ...row,
  ]);

  return {
    dryRun: request.dryRun,
    status: Status.Success,
    numberOfRowsProcessed: rows.length,
    numberOfRowsPassed: rows.length,
    numberOfRowsFailed: 0,
    importResultsCsv: unparse([['status', 'details', ...header], ...results], {
      newline: '\n',
    }),
  };
};

/**
 * The push channel as the page sees it: `socket.on(channel, listener)`.
 * engine.io-client binds `WebSocket` when it is first imported, before MSW can
 * patch it, so MSW never sees the socket; the frames come from here instead.
 */
export interface PushSocket {
  on: (channel: string, listener: (frame: string) => void) => void;
  off: (channel: string) => void;
}

export interface CsvImportServer {
  /** Every importAsync call, in order. */
  requests: ImportRequest[];
  /** The socket that delivers each job's completion frame. */
  socket: PushSocket;
}

/**
 * The server side of the import page: its CSV documentation, the job list,
 * `importAsync`, the job result and the websocket that says a job is done.
 * Each job completes at once; the result is `detail` applied to every row the
 * page sent, as EntityCsv reports a CSV that passes.
 */
export const serveCsvImport = (
  header: string[],
  detail: RowDetail
): CsvImportServer => {
  const listeners = new Map<string, (frame: string) => void>();
  const server: CsvImportServer = {
    requests: [],
    socket: {
      on: (channel, listener) => listeners.set(channel, listener),
      off: (channel) => listeners.delete(channel),
    },
  };
  const results = new Map<string, CSVImportResult>();

  worker.use(
    http.get('/api/v1/csv/documentation/:entityType', () =>
      HttpResponse.json(documentationOf(header))
    ),
    http.get('/api/v1/csvAsyncJobs', () => HttpResponse.json([])),
    http.put('*/importAsync', async ({ request }) => {
      const url = new URL(request.url);
      const csv = await request.text();
      const sent: ImportRequest = {
        path: url.pathname,
        dryRun: url.searchParams.get('dryRun') === 'true',
        recursive: url.searchParams.get('recursive') === 'true',
        csv,
        rows: parse<string[]>(csv, { skipEmptyLines: true }).data,
      };
      server.requests.push(sent);
      const jobId = String(100 + server.requests.length);
      results.set(jobId, importResultOf(sent, detail));
      // The completion frame is thin; the page fetches the result by job id.
      // It may beat the response, as it can from the server: the page holds it.
      listeners.get('csvImportChannel')?.(
        JSON.stringify({ jobId, status: 'COMPLETED' })
      );

      return HttpResponse.json({
        jobId,
        message: 'Import is in progress.',
      });
    }),
    http.get('/api/v1/csvAsyncJobs/:jobId/import-result', ({ params }) =>
      HttpResponse.json(results.get(String(params.jobId)))
    )
  );

  return server;
};
