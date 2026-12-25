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

export type ArticlesView = 'all' | 'needs-review' | 'mine' | 'following';

export const ARTICLES_VIEWS: { id: ArticlesView; label: string }[] = [
  { id: 'all', label: 'label.all' },
  { id: 'needs-review', label: 'label.needs-review' },
  { id: 'mine', label: 'label.mine' },
  { id: 'following', label: 'label.following' },
];

/** The search filter behind a view; nothing for the one that shows every article. */
export const getArticlesViewFilter = (view: ArticlesView, userId: string) => {
  const clauses: Record<ArticlesView, object[]> = {
    all: [],
    'needs-review': [{ term: { entityStatus: EntityStatus.InReview } }],
    mine: [
      {
        nested: { path: 'owners', query: { term: { 'owners.id': userId } } },
      },
    ],
    following: [{ term: { followers: userId } }],
  };

  return { query: { bool: { must: clauses[view] } } };
};
