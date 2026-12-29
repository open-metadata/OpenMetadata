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
import { ArticleSortOption } from '../../../../constants/ContextCenter.constants';
import { EntityStatus } from '../../../../generated/entity/data/page';

/** The sizes of the design, whose first one is also the default. */
export const ARTICLES_PAGE_SIZES = [25, 50, 100];

export type ArticlesColumnId =
  | 'name'
  | 'folder'
  | 'owner'
  | 'status'
  | 'updated';

export interface ArticlesColumn {
  id: ArticlesColumnId;
  label: string;
  /** Its sort when first picked; picking it again turns the order around. */
  sort: ArticleSortOption;
  widthClassName: string;
}

const makeColumn = (
  id: ArticlesColumnId,
  widthClassName: string,
  sort: Omit<ArticleSortOption, 'id' | 'label'>
): ArticlesColumn => ({
  id,
  label: `label.${id}`,
  sort: { ...sort, id, label: `label.${id}` },
  widthClassName,
});

export const ARTICLES_COLUMNS: ArticlesColumn[] = [
  makeColumn('name', 'tw:w-[36%]', {
    esSortField: 'displayName.keyword',
    restSortBy: 'displayName',
    sortOrder: 'asc',
  }),
  makeColumn('folder', 'tw:w-[23%]', {
    esSortField: 'parent.displayName.keyword',
    sortOrder: 'asc',
  }),
  makeColumn('owner', 'tw:w-[12%]', {
    esSortField: 'ownerDisplayName',
    sortOrder: 'asc',
  }),
  makeColumn('status', 'tw:w-[13%]', {
    esSortField: 'entityStatus',
    sortOrder: 'asc',
  }),
  makeColumn('updated', 'tw:w-[12%]', {
    esSortField: 'updatedAt',
    restSortBy: 'updatedAt',
    sortOrder: 'desc',
  }),
];

export const ARTICLE_STATUSES = [
  EntityStatus.Approved,
  EntityStatus.InReview,
  EntityStatus.Draft,
  EntityStatus.Rejected,
  EntityStatus.Deprecated,
];

export const ARTICLE_STATUS_LABELS: Partial<Record<EntityStatus, string>> = {
  [EntityStatus.Approved]: 'label.approved',
  [EntityStatus.InReview]: 'label.in-review',
  [EntityStatus.Draft]: 'label.draft',
  [EntityStatus.Rejected]: 'label.rejected',
  [EntityStatus.Deprecated]: 'label.deprecated',
};
