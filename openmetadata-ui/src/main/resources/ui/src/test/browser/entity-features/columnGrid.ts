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

/**
 * The server side of Column Bulk Operations: `GET /columns/grid` (cursor
 * paged, filtered by `columnNamePattern`) and `POST /columns/bulk-update-async`,
 * recording every request the page sends.
 */
import { http, HttpResponse } from 'msw';
import { BulkColumnUpdateRequest } from '../../../generated/api/data/bulkColumnUpdateRequest';
import {
  ColumnChild,
  ColumnGridItem,
  ColumnGridResponse,
  MetadataStatus,
} from '../../../generated/api/data/columnGridResponse';
import { worker } from '../msw';

export const TABLES = ['svc.db.schema.orders', 'svc.db.schema.orders_copy'];

/** One column found in each of `tables`, with the same metadata everywhere. */
export const gridColumn = (
  columnName: string,
  tables = [TABLES[0]],
  children?: ColumnChild[]
): ColumnGridItem => ({
  columnName,
  hasVariations: false,
  metadataStatus: MetadataStatus.Missing,
  totalOccurrences: tables.length,
  groups: [
    {
      groupId: `${columnName}-group`,
      dataType: children ? 'STRUCT' : 'VARCHAR',
      occurrenceCount: tables.length,
      metadataStatus: MetadataStatus.Missing,
      children,
      occurrences: tables.map((entityFQN) => ({
        columnFQN: `${entityFQN}.${columnName}`,
        entityFQN,
        entityType: 'table',
        serviceName: 'svc',
        databaseName: 'db',
        schemaName: 'schema',
      })),
    },
  ],
});

export interface ColumnGridServer {
  /** Each grid request's query, in order. */
  requests: URLSearchParams[];
  /** Each bulk update body, in order. */
  updates: BulkColumnUpdateRequest[];
}

/**
 * Serves `columns` `size` at a time (the cursor is the next offset), keeping
 * the columns whose name contains `columnNamePattern`. The totals count every
 * match, as the server's first page does. `hold` delays a response until the
 * promise it returns settles, for tests of responses that arrive late.
 */
export const serveColumnGrid = (
  columns: ColumnGridItem[],
  hold: (params: URLSearchParams) => Promise<void> | void = () => undefined
): ColumnGridServer => {
  const server: ColumnGridServer = { requests: [], updates: [] };

  worker.use(
    http.get('/api/v1/columns/grid', async ({ request }) => {
      const params = new URL(request.url).searchParams;
      server.requests.push(params);
      await hold(params);
      const pattern = (params.get('columnNamePattern') ?? '').toLowerCase();
      const hits = columns.filter((c) =>
        c.columnName.toLowerCase().includes(pattern)
      );
      const offset = Number(params.get('cursor') ?? 0);
      const size = Number(params.get('size') ?? 25);
      const next = offset + size;
      const body: ColumnGridResponse = {
        columns: hits.slice(offset, next),
        cursor: next < hits.length ? String(next) : undefined,
        totalUniqueColumns: hits.length,
        totalOccurrences: hits.reduce((sum, c) => sum + c.totalOccurrences, 0),
      };

      return HttpResponse.json(body);
    }),
    http.post('/api/v1/columns/bulk-update-async', async ({ request }) => {
      server.updates.push((await request.json()) as BulkColumnUpdateRequest);

      return HttpResponse.json({
        jobId: `bulk-job-${server.updates.length}`,
        message: 'Bulk column update is in progress.',
      });
    })
  );

  return server;
};

/** A promise and the function that settles it. */
export const gate = () => {
  let open = () => undefined as void;
  const closed = new Promise<void>((resolve) => {
    open = resolve;
  });

  return { closed, open };
};
