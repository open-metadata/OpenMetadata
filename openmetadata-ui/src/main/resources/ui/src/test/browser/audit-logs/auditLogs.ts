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
import { User } from '../../../generated/entity/teams/user';
import { AuditLogEntry } from '../../../types/auditLogs.interface';
import { uid } from '../fixtures/entities';
import { worker } from '../msw';

const SUMMARY: Record<string, string> = {
  entityCreated: 'Created',
  entitySoftDeleted: 'Soft deleted',
  entityRestored: 'Restored',
};

/**
 * One audit log row as `GET /audit/logs` returns it; the summary is the one
 * AuditLogRepository#computeSummary writes for the event.
 */
export const auditEntry = (
  i: number,
  {
    eventType = 'entityCreated',
    userName = 'admin',
    entityType = 'table',
    entityFQN = `svc.db.schema.orders_${String(i).padStart(2, '0')}`,
    eventTs = Date.now() - i * 60_000,
  }: Partial<AuditLogEntry> = {}
): AuditLogEntry => ({
  id: i,
  changeEventId: uid('ce000000', i),
  eventTs,
  eventType,
  userName,
  actorType: 'USER',
  entityType,
  entityId: uid('e0000000', i),
  entityFQN,
  createdAt: eventTs,
  summary: `${SUMMARY[eventType]} ${entityType}: ${entityFQN}`,
});

/**
 * `GET /audit/logs` as AuditLogRepository serves it: newest first, the
 * equality filters, the time window and the full-text `q` (matched on the
 * lower-cased row, as the server's search_text is), with before/after cursors.
 */
export const serveAuditLogs = (entries: AuditLogEntry[]) => {
  const requests: URLSearchParams[] = [];
  worker.use(
    http.get('/api/v1/audit/logs', ({ request }) => {
      const params = new URL(request.url).searchParams;
      requests.push(params);
      const get = (key: string) => params.get(key) ?? undefined;
      const q = get('q')?.toLowerCase();
      const startTs = Number(get('startTs') ?? 0);
      const endTs = Number(get('endTs') ?? Number.MAX_SAFE_INTEGER);
      const matchesFilters = (entry: AuditLogEntry) =>
        (['userName', 'entityType', 'eventType', 'actorType'] as const).every(
          (key) => !get(key) || entry[key] === get(key)
        );
      const inWindow = ({ eventTs = 0 }: AuditLogEntry) =>
        eventTs >= startTs && eventTs <= endTs;
      const matchesSearch = (entry: AuditLogEntry) =>
        !q || JSON.stringify(entry).toLowerCase().includes(q);
      const matches = entries.filter(
        (entry) =>
          matchesFilters(entry) && inWindow(entry) && matchesSearch(entry)
      );
      const limit = Number(get('limit') ?? 25);
      const before = get('before');
      const start = before
        ? Math.max(Number(before) - limit, 0)
        : Number(get('after') ?? 0);
      const end = start + limit;

      return HttpResponse.json({
        data: matches.slice(start, end),
        paging: {
          total: matches.length,
          ...(end < matches.length && { after: String(end) }),
          ...(start > 0 && { before: String(start) }),
        },
      });
    })
  );

  return requests;
};

/** `GET /search/query?index=user_search_index`, the User and Bot filters' lookup. */
export const serveUserSearch = (users: User[]) => {
  const queries: string[] = [];
  worker.use(
    http.get('/api/v1/search/query', ({ request }) => {
      const params = new URL(request.url).searchParams;
      if (!params.get('index')?.startsWith('user')) {
        return undefined;
      }
      const q = (params.get('q') ?? '').replaceAll('*', '').toLowerCase();
      queries.push(q);
      const hits = users.filter((user) => user.name.includes(q));

      return HttpResponse.json({
        hits: {
          total: { value: hits.length, relation: 'eq' },
          hits: hits.map((user) => ({
            _index: 'user_search_index',
            _id: user.id,
            _source: user,
          })),
        },
        aggregations: {},
      });
    })
  );

  return queries;
};

export interface ExportServer {
  exports: URLSearchParams[];
  jobPolls: number;
  results: string[];
}

/**
 * The export endpoints: `GET /export` starts a job (its id names a
 * background_jobs row, so it is numeric), the job reports COMPLETED once
 * polled, and `/result` serves the exported rows as JSON.
 */
export const serveAuditLogExport = (rows: AuditLogEntry[]) => {
  const server: ExportServer = { exports: [], jobPolls: 0, results: [] };
  const jobId = '42';
  worker.use(
    http.get('/api/v1/audit/logs/export', ({ request }) => {
      server.exports.push(new URL(request.url).searchParams);

      return HttpResponse.json({
        jobId,
        message: 'Export job started.',
      });
    }),
    http.get('/api/v1/audit/logs/export/:jobId', ({ params }) => {
      server.jobPolls += 1;

      return HttpResponse.json({
        jobId: String(params.jobId),
        status: 'COMPLETED',
        progress: rows.length,
        total: rows.length,
      });
    }),
    http.get('/api/v1/audit/logs/export/:jobId/result', ({ params }) => {
      server.results.push(String(params.jobId));

      return new HttpResponse(JSON.stringify(rows), {
        headers: { 'Content-Type': 'application/json' },
      });
    })
  );

  return server;
};
