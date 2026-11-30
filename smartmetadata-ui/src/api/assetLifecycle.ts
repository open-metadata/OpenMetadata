/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0.
 *
 * Official table/entity lifecycle writes used by the details-page Manage
 * menu: async recursive delete, restore, and CSV export.
 * Server paths come from openmetadata-service TableResource
 * (`/v1/tables/async/{id}`, `/v1/tables/restore`,
 * `/v1/tables/name/{fqn}/exportAsync`) and the per-type collection map.
 */
import { apiRequest } from '@/api/client';
import { markCsvJobOwned, notifyCsvJobsRefresh } from '@/api/csvJobs';
import { resolveCollection } from '@/catalog/entityRoutes';
import type { AsyncDeleteJob } from '@/ingestion/serviceDelete';
import { getEncodedFqn } from '@/utils/fqnPaths';

export interface CsvExportJob {
  jobId?: string;
  message?: string;
}

function requireCollection(entityType: string): string {
  const collection = resolveCollection(entityType);
  if (!collection) {
    throw new Error(`No collection for entity type "${entityType}"`);
  }
  return collection;
}

/**
 * Official `deleteAsyncEntity` (rest/miscAPI.ts) against the server
 * collection path: DELETE /v1/{collection}/async/{id}?hardDelete&recursive.
 * Table details pass recursive=true (TableDetailsPageV1 isRecursiveDelete).
 */
export async function deleteAsyncAsset(
  entityType: string,
  id: string,
  options: { hardDelete: boolean; recursive: boolean },
): Promise<AsyncDeleteJob> {
  const collection = requireCollection(entityType);
  return apiRequest<AsyncDeleteJob>(
    `/v1/${collection}/async/${encodeURIComponent(id)}`,
    {
      method: 'DELETE',
      query: { hardDelete: options.hardDelete, recursive: options.recursive },
    },
  );
}

/**
 * Official `restoreTable` (rest/tableAPI.ts): PUT /v1/{collection}/restore with {id}.
 */
export async function restoreAsset(entityType: string, id: string): Promise<{ version?: number }> {
  const collection = requireCollection(entityType);
  return apiRequest<{ version?: number }>(`/v1/${collection}/restore`, {
    method: 'PUT',
    json: { id },
  });
}

/**
 * Official `exportTableDetailsInCSV` (rest/tableAPI.ts):
 * GET /v1/tables/name/{encodedFqn}/exportAsync. Claims the job for the
 * CSV tray, same contract as exportGlossaryInCSVFormat.
 */
export async function exportTableDetailsInCSV(fqn: string): Promise<CsvExportJob> {
  const job = await apiRequest<CsvExportJob>(
    `/v1/tables/name/${getEncodedFqn(fqn)}/exportAsync`,
  );
  markCsvJobOwned(job.jobId);
  notifyCsvJobsRefresh();
  return job;
}
