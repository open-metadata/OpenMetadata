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

import { chunk } from 'lodash';
import { SearchIndex } from '../../../../../../enums/search.enum';
import {
  AccessCheck,
  AccessPrincipal,
  Operation,
  Type,
} from '../../../../../../generated/api/permissions/accessEvaluation';
import { ResourceDescriptor } from '../../../../../../generated/entity/policies/accessControl/resourceDescriptor';
import { evaluateAccess } from '../../../../../../rest/permissionAPI';
import { searchQuery } from '../../../../../../rest/searchAPI';

export async function searchPrincipals(
  text: string,
  page = 1,
  signal?: AbortSignal
) {
  // Reserve space for both teams and users within the 25-principal evaluation limit.
  const pageSize = 12;
  const load = async (searchIndex: SearchIndex.USER | SearchIndex.TEAM) => {
    const { hits } = await searchQuery({
      searchIndex,
      signal,
      query: text.trim() || '*',
      pageNumber: page,
      pageSize,
      ...(!text.trim() && { sortField: 'name.keyword', sortOrder: 'asc' }),
      trackTotalHits: true,
      fetchSource: true,
      includeAggregations: false,
      includeFields: ['name', 'displayName', 'userCount', 'isBot'],
    });
    const type = searchIndex === SearchIndex.USER ? Type.User : Type.Team;

    return {
      more: page * pageSize < hits.total.value,
      items: hits.hits.map(({ _source }) => ({
        userCount: 'userCount' in _source ? _source.userCount : undefined,
        isBot: 'isBot' in _source && _source.isBot,
        principal: { name: _source.name, type },
        displayName: _source.displayName,
      })),
    };
  };
  const [users, teams] = await Promise.all([
    load(SearchIndex.USER),
    load(SearchIndex.TEAM),
  ]);

  return {
    more: users.more || teams.more,
    items: [...users.items, ...teams.items],
  };
}

async function evaluateBatch(
  principal: AccessPrincipal,
  checks: AccessCheck[],
  signal: AbortSignal
) {
  if (signal.aborted) {
    throw signal.reason;
  }
  const { data } = await evaluateAccess(
    { principals: [principal], checks },
    signal
  );
  if (data.results.length !== checks.length) {
    throw new Error('Incomplete permission matrix');
  }

  return data.results;
}

export async function evaluateResources(
  principal: AccessPrincipal,
  resources: ResourceDescriptor[],
  signal: AbortSignal
) {
  const checks = resources.flatMap(({ name, operations }) =>
    name && name !== 'all'
      ? (operations ?? [])
          .filter((operation) => operation !== Operation.All)
          .map((operation) => ({ resource: name, operation }))
      : []
  );
  const rows = [];
  // A single team evaluation may expand to 200 members, so keep one batch in flight.
  for (const batch of chunk(checks, 50)) {
    const results = await evaluateBatch(principal, batch, signal);
    for (const { check, saved } of results) {
      rows.push({
        resource: check.resource,
        operation: check.operation,
        policy: saved.decidedBy?.policy,
        access: saved.reason === 'NoRule' ? 'NotAllow' : saved.decision,
      });
    }
  }

  return rows;
}
export const searchAssets = async (
  input: string,
  descriptors: { name?: string }[]
) => {
  const response = await searchQuery({
    searchIndex: SearchIndex.ALL,
    query: input.trim() || '*',
    pageSize: 25,
    fetchSource: true,
    includeFields: ['entityType', 'fullyQualifiedName'],
  });

  return response.hits.hits.flatMap(
    ({ _source: { entityType: resource, fullyQualifiedName: assetFqn } }) =>
      resource && assetFqn && descriptors.some((item) => item.name === resource)
        ? [
            {
              id: resource + ':' + assetFqn,
              label: assetFqn,
              supportingText: resource,
              value: { resource, assetFqn },
            },
          ]
        : []
  );
};

export function availableOperations(
  descriptors: ResourceDescriptor[],
  resource?: string
): Operation[] {
  return [
    ...new Set(
      descriptors
        .filter(
          (item) => item.name !== 'all' && (!resource || item.name === resource)
        )
        .flatMap((item) => item.operations ?? [])
    ),
  ].filter((op) => op !== Operation.All);
}
