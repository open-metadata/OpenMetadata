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
import { SearchIndex } from '../enums/search.enum';
import { Paging } from '../generated/type/paging';
import type { CursorPageParams } from '../hooks/useCursorPagedList';
import { searchQuery } from '../rest/searchAPI';

export interface SearchPageRequest {
  query: string;
  queryFilter?: Record<string, unknown>;
  searchIndex: SearchIndex;
  sortField: string;
  sortOrder: 'asc' | 'desc';
  includeDeleted?: boolean;
}

/** Search pages by offset; carrying the offset as the cursor lets one list page over both. */
export const getOffsetPaging = (
  offset: number,
  limit: number,
  total: number
): Paging => ({
  total,
  before: offset > 0 ? String(Math.max(0, offset - limit)) : undefined,
  after: offset + limit < total ? String(offset + limit) : undefined,
});

export const getCursorOffset = ({
  after,
  before,
}: Pick<CursorPageParams, 'after' | 'before'>): number =>
  Number(after ?? before ?? 0);

/** One page of search results, in the shape a cursor-paged list endpoint answers with. */
export const fetchSearchPage = async <T>(
  request: SearchPageRequest,
  params: CursorPageParams
): Promise<{ data: T[]; paging: Paging }> => {
  const offset = getCursorOffset(params);
  const { hits } = await searchQuery({
    ...request,
    pageNumber: offset / params.limit + 1,
    pageSize: params.limit,
  });

  return {
    data: hits.hits.map((hit) => hit._source as unknown as T),
    paging: getOffsetPaging(
      offset,
      params.limit,
      hits.total?.value ?? hits.hits.length
    ),
  };
};

/** How many things a search finds, without reading any of them. */
export const countSearchMatches = async (
  request: SearchPageRequest
): Promise<number> => {
  const { hits } = await searchQuery({
    ...request,
    pageNumber: 1,
    pageSize: 0,
    trackTotalHits: true,
  });

  return hits.total?.value ?? 0;
};
