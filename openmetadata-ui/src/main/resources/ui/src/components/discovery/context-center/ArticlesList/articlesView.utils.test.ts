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
import { getArticlesViewFilter } from './articlesView.utils';

const mustOf = (view: Parameters<typeof getArticlesViewFilter>[0]) =>
  getArticlesViewFilter(view, 'user-id').query.bool.must;

describe('getArticlesViewFilter', () => {
  it('leaves nothing out of the view that shows all', () => {
    expect(mustOf('all')).toEqual([]);
  });

  it('keeps the articles that wait for a review', () => {
    expect(mustOf('needs-review')).toEqual([
      { term: { entityStatus: 'In Review' } },
    ]);
  });

  it('keeps the articles the person owns', () => {
    expect(mustOf('mine')).toEqual([
      {
        nested: { path: 'owners', query: { term: { 'owners.id': 'user-id' } } },
      },
    ]);
  });

  it('keeps the articles the person follows', () => {
    expect(mustOf('following')).toEqual([{ term: { followers: 'user-id' } }]);
  });
});
