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
  InlineReview,
  Status,
} from '../../../../generated/entity/feed/inlineReview';
import { countAccepted, getDataAssets } from './ArticlePage.utils';

const decided = (status: Status, decidedAt: number) =>
  ({ status, decidedAt } as InlineReview);

describe('countAccepted', () => {
  const reviews = [
    decided(Status.Accepted, 10),
    decided(Status.Accepted, 20),
    decided(Status.Accepted, 30),
    decided(Status.Rejected, 30),
  ];

  it('counts what was accepted since the draft was started', () => {
    expect(countAccepted(reviews, 20)).toBe(2);
  });

  it('counts nothing without a draft', () => {
    expect(countAccepted(reviews)).toBe(0);
  });
});

describe('getDataAssets', () => {
  it('leaves out the organization, which every new article is linked to', () => {
    const table = { id: '1', type: 'table' };

    expect(
      getDataAssets({ relatedEntities: [{ id: '2', type: 'team' }, table] })
    ).toEqual([table]);
  });

  it('has nothing for an article that is linked to nothing', () => {
    expect(getDataAssets({})).toEqual([]);
  });
});
