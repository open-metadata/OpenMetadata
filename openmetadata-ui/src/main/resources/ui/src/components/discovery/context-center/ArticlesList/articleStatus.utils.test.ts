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
import { EntityStatus } from '../../../../generated/entity/data/page';
import {
  getArticleStatus,
  getArticleStatusFilter,
} from './articleStatus.utils';

describe('getArticleStatus', () => {
  it.each([
    [EntityStatus.Unprocessed, '<p>Text</p>', EntityStatus.Approved],
    [EntityStatus.Unprocessed, '', EntityStatus.Draft],
    [undefined, '', EntityStatus.Draft],
    [EntityStatus.InReview, '<p>Text</p>', EntityStatus.InReview],
    [EntityStatus.Rejected, '', EntityStatus.Rejected],
  ])('of %s with the text "%s" is %s', (entityStatus, description, shown) => {
    expect(
      getArticleStatus({ description: description as string, entityStatus })
    ).toBe(shown);
  });
});

describe('getArticleStatusFilter', () => {
  it('narrows nothing without a status', () => {
    expect(getArticleStatusFilter([])).toBeUndefined();
  });

  it('asks for articles, not quick links, with the status itself', () => {
    expect(getArticleStatusFilter([EntityStatus.InReview])).toEqual({
      query: {
        bool: {
          must: [
            {
              bool: {
                should: [{ term: { entityStatus: EntityStatus.InReview } }],
              },
            },
          ],
          must_not: [{ term: { pageType: 'QuickLink' } }],
        },
      },
    });
  });
});
