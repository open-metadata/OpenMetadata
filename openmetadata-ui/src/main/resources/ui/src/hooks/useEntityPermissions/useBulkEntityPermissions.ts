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
  QueryClient,
  useQueries,
  useQuery,
  useQueryClient,
} from '@tanstack/react-query';
import { chunk } from 'lodash';
import { useCallback, useMemo } from 'react';
import { OperationPermission } from '../../context/PermissionProvider/PermissionProvider.interface';
import { ResourceEntity } from '../../enums/permissions.enum';
import {
  getEntityPermissionByFqn,
  getEntityPermissionsByFqns,
} from '../../rest/permissionAPI';
import {
  DerivedPermissionFlags,
  getDerivedPermissionFlags,
} from '../../utils/PermissionDerivation';
import {
  DEFAULT_ENTITY_PERMISSION,
  getOperationPermissions,
} from '../../utils/PermissionsUtils';
import {
  permissionQueryKeys,
  PERMISSION_STALE_TIME,
} from './permissionQueryKeys';

/** The server's cap on one batch (ADR:2026-12-18-bulk-entity-permissions-are-fetched-by-name-in-one-post). */
export const PERMISSIONS_BY_NAME_BATCH_SIZE = 100;

export interface UseBulkEntityPermissionsResult {
  permissionsByFqn: Record<string, OperationPermission>;
  flagsByFqn: Record<string, DerivedPermissionFlags>;
  isLoading: boolean;
}

const hasFreshPermission = (
  queryClient: QueryClient,
  resource: ResourceEntity,
  fqn: string
) => {
  const state = queryClient.getQueryState(
    permissionQueryKeys.entity(resource, fqn)
  );

  return Boolean(
    state?.data &&
      !state.isInvalidated &&
      Date.now() - state.dataUpdatedAt < PERMISSION_STALE_TIME
  );
};

/**
 * Fetches, in batches of PERMISSIONS_BY_NAME_BATCH_SIZE, the FQNs the cache
 * has no fresh answer for, and seeds each answer under the single-entity key.
 * An entry the server could not evaluate seeds nothing, so its row degrades.
 * A failed batch still lets the others seed, then fails the query so React
 * Query retries it instead of keeping the gap as a success. Nothing is seeded
 * once `signal` aborts: removing the permission cache (as logout does) aborts
 * it, and a late answer must not re-create the previous user's entries.
 */
const seedMissingPermissions = async (
  queryClient: QueryClient,
  resource: ResourceEntity,
  fqns: string[],
  signal: AbortSignal
) => {
  const missing = fqns.filter(
    (fqn) => !hasFreshPermission(queryClient, resource, fqn)
  );
  const batches = await Promise.allSettled(
    chunk(missing, PERMISSIONS_BY_NAME_BATCH_SIZE).map((names) =>
      // One request per batch of PERMISSIONS_BY_NAME_BATCH_SIZE names, not per row.
      // eslint-disable-next-line openmetadata-imports/no-api-calls-in-iteration
      getEntityPermissionsByFqns(resource, names, signal)
    )
  );
  if (signal.aborted) {
    throw new DOMException('Aborted', 'AbortError');
  }
  let failure: unknown;
  batches.forEach((batch) => {
    if (batch.status === 'rejected') {
      failure = batch.reason;
    } else {
      batch.value.data.forEach(({ name, permission }) => {
        if (permission) {
          queryClient.setQueryData(
            permissionQueryKeys.entity(resource, name),
            getOperationPermissions(permission)
          );
        }
      });
    }
  });
  if (failure) {
    throw failure;
  }

  return missing;
};

/**
 * Row-level permissions for list views, in one request per page. The batch
 * seeds each row's answer under permissionQueryKeys.entity, the key
 * useEntityPermissions reads, so a row the user already opened as a detail
 * page is not refetched, and opening a row after the list costs nothing.
 * The per-row queries below only read that cache; they never fetch on their
 * own. A failed row degrades to no-permission instead of failing the list.
 *
 * Deliberately asymmetric with useEntityPermissions: no `deleted` option
 * (a list mixes deleted and non-deleted rows, so gating can't be one value
 * for the whole call — apply `deleted` per row via
 * `getDerivedPermissionFlags(permission, row.deleted)` at the call site
 * instead of here), and no `error` (a failed row already degrades silently
 * to DEFAULT_ENTITY_PERMISSION above; surfacing per-row fetch errors, like
 * per-row gating, is the caller's job).
 */
export const useBulkEntityPermissions = (
  resource: ResourceEntity,
  fqns: string[]
): UseBulkEntityPermissionsResult => {
  const queryClient = useQueryClient();
  // Keyed on content, not array identity: callers re-map their rows every render.
  const fqnsKey = JSON.stringify(fqns);
  const validFqns = useMemo(
    () => [...new Set((JSON.parse(fqnsKey) as string[]).filter(Boolean))],
    [fqnsKey]
  );
  const sortedFqns = useMemo(() => [...validFqns].sort(), [validFqns]);

  const batch = useQuery({
    queryKey: permissionQueryKeys.bulk(resource, sortedFqns),
    queryFn: ({ signal }) =>
      seedMissingPermissions(queryClient, resource, sortedFqns, signal),
    enabled: sortedFqns.length > 0,
    // No staleTime of its own: each run re-checks every row's freshness and
    // asks only for the stale ones, so a run with nothing stale sends nothing.
  });

  return useQueries({
    queries: validFqns.map((fqn) => ({
      queryKey: permissionQueryKeys.entity(resource, fqn),
      // Only for an explicit refetch: the batch above is what fills this key.
      queryFn: async () =>
        getOperationPermissions(await getEntityPermissionByFqn(resource, fqn)),
      enabled: false,
      staleTime: PERMISSION_STALE_TIME,
    })),
    combine: useCallback(
      (results: Array<{ data?: OperationPermission }>) => {
        const permissionsByFqn: Record<string, OperationPermission> = {};
        const flagsByFqn: Record<string, DerivedPermissionFlags> = {};
        validFqns.forEach((fqn, index) => {
          const permission = results[index]?.data ?? DEFAULT_ENTITY_PERMISSION;
          permissionsByFqn[fqn] = permission;
          flagsByFqn[fqn] = getDerivedPermissionFlags(permission);
        });

        return {
          permissionsByFqn,
          flagsByFqn,
          isLoading: batch.isLoading && results.some((result) => !result.data),
        };
      },
      [validFqns, batch.isLoading]
    ),
  });
};
