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

import { useQuery } from '@tanstack/react-query';
import { EntityType } from '../../../../enums/entity.enum';
import { SearchIndex } from '../../../../enums/search.enum';
import { EntityReference } from '../../../../generated/entity/type';
import { searchQuery } from '../../../../rest/searchAPI';
import {
  formatTeamsResponse,
  formatUsersResponse,
} from '../../../../utils/APIUtils';
import { getEntityReferenceListFromEntities } from '../../../../utils/EntityReferenceUtils';
import { getTermQuery } from '../../../../utils/SearchPureUtils';

const OWNER_PAGE_SIZE = 25;

const searchOwners = async (query: string): Promise<EntityReference[]> => {
  const [users, teams] = await Promise.all([
    searchQuery({
      query,
      pageNumber: 1,
      pageSize: OWNER_PAGE_SIZE,
      queryFilter: getTermQuery({ isBot: 'false' }),
      sortField: 'displayName.keyword',
      sortOrder: 'asc',
      searchIndex: SearchIndex.USER,
    }),
    searchQuery({
      query,
      pageNumber: 1,
      pageSize: OWNER_PAGE_SIZE,
      queryFilter: getTermQuery({}, 'must', undefined, {
        matchTerms: { teamType: 'Group' },
      }),
      sortField: 'displayName.keyword',
      sortOrder: 'asc',
      searchIndex: SearchIndex.TEAM,
    }),
  ]);

  return [
    ...getEntityReferenceListFromEntities(
      formatTeamsResponse(teams.hits.hits),
      EntityType.TEAM
    ),
    ...getEntityReferenceListFromEntities(
      formatUsersResponse(users.hits.hits),
      EntityType.USER
    ),
  ];
};

/** The users and teams whose name matches `query`, for the process owner picker. */
export const useProcessOwnerOptions = (query: string, isEnabled: boolean) =>
  useQuery({
    queryKey: ['business-process-owner-options', query],
    queryFn: () => searchOwners(query),
    enabled: isEnabled,
    staleTime: 30_000,
  }).data ?? [];
