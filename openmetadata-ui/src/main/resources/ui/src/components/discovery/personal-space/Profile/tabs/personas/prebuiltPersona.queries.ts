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

import { queryOptions } from '@tanstack/react-query';
import { SearchIndex } from '../../../../../../enums/search.enum';
import {
  Persona,
  ProviderType,
} from '../../../../../../generated/entity/teams/persona';
import { User } from '../../../../../../generated/entity/teams/user';
import { getAllPersonas } from '../../../../../../rest/PersonaAPI';
import {
  docStoreQueryFn,
  docStoreQueryKey,
} from '../../../../../../rest/queries/docStoreQuery';
import { searchQueryPost } from '../../../../../../rest/searchAPI';
import {
  PERSONA_MEMBERS_PAGE_SIZE,
  PREBUILT_PERSONAS_LIMIT,
} from './prebuiltPersona.constants';
import { getMembersQueryFilter } from './prebuiltPersona.utils';

/** Invalidate this key to refresh both lists' tab counts and the prebuilt cards. */
export const PERSONA_LISTS_QUERY_KEY = ['personas'] as const;

export const prebuiltPersonasQuery = queryOptions({
  queryKey: [...PERSONA_LISTS_QUERY_KEY, 'prebuilt'],
  queryFn: async () =>
    (
      await getAllPersonas({
        fields: 'userCount',
        limit: PREBUILT_PERSONAS_LIMIT,
        provider: ProviderType.System,
      })
    ).data,
});

export const customPersonaCountQuery = queryOptions({
  queryKey: [...PERSONA_LISTS_QUERY_KEY, 'custom-count'],
  queryFn: async () =>
    (await getAllPersonas({ limit: 0, excludeProvider: ProviderType.System }))
      .paging.total,
});

export const layoutDocumentQuery = (fqn: string) =>
  queryOptions({
    queryKey: docStoreQueryKey(fqn),
    queryFn: docStoreQueryFn(fqn),
    retry: false,
  });

/** One page of the people who hold a persona, directly or through a team. */
export const personaMembersQuery = (
  { users = [], teams = [] }: Pick<Persona, 'users' | 'teams'>,
  searchText: string,
  page: number
) =>
  queryOptions({
    queryKey: [
      'personaMembers',
      users.map(({ id }) => id),
      teams.map(({ id }) => id),
      searchText,
      page,
    ],
    queryFn: async ({ signal }) => {
      const queryFilter = getMembersQueryFilter(users, teams);
      if (!queryFilter) {
        return { members: [] as User[], total: 0 };
      }
      const { hits } = await searchQueryPost({
        pageNumber: page,
        pageSize: PERSONA_MEMBERS_PAGE_SIZE,
        query: searchText,
        queryFilter,
        searchIndex: SearchIndex.USER,
        signal,
        sortField: 'displayName.keyword',
        sortOrder: 'asc',
        trackTotalHits: true,
      });

      return {
        members: hits.hits.map(({ _source }) => _source as User),
        total: hits.total.value,
      };
    },
  });
