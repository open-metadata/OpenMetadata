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
import { searchQuery } from '../rest/searchAPI';
import {
  countSearchMatches,
  fetchSearchPage,
  getOffsetPaging,
} from './SearchPagedList.utils';

jest.mock('../rest/searchAPI', () => ({ searchQuery: jest.fn() }));

const REQUEST = {
  query: '',
  searchIndex: SearchIndex.KNOWLEDGE_PAGE_INDEX,
  sortField: 'updatedAt',
  sortOrder: 'desc',
} as const;

describe('SearchPagedList.utils', () => {
  it.each([
    ['the first page', 0, { before: undefined, after: '15' }],
    ['a middle page', 15, { before: '0', after: '30' }],
    ['the last page', 30, { before: '15', after: undefined }],
  ])('links %s to its neighbours', (_, offset, links) => {
    expect(getOffsetPaging(offset, 15, 40)).toEqual({ total: 40, ...links });
  });

  it('has no next page when the last page is exactly full', () => {
    expect(getOffsetPaging(15, 15, 30).after).toBeUndefined();
  });

  it('turns the cursor into the page the search expects', async () => {
    (searchQuery as jest.Mock).mockResolvedValue({
      hits: { total: { value: 40 }, hits: [{ _source: { id: 'a' } }] },
    });

    const page = await fetchSearchPage(REQUEST, { after: '30', limit: 15 });

    expect(searchQuery).toHaveBeenCalledWith({
      ...REQUEST,
      pageNumber: 3,
      pageSize: 15,
    });
    expect(page).toEqual({
      data: [{ id: 'a' }],
      paging: { total: 40, before: '15', after: undefined },
    });
  });

  it('counts every match without reading one', async () => {
    (searchQuery as jest.Mock).mockResolvedValue({
      hits: { total: { value: 12000 }, hits: [] },
    });

    await expect(countSearchMatches(REQUEST)).resolves.toBe(12000);
    expect(searchQuery).toHaveBeenLastCalledWith({
      ...REQUEST,
      pageNumber: 1,
      pageSize: 0,
      trackTotalHits: true,
    });
  });
});
