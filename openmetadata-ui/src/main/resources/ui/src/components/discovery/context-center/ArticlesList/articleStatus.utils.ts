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
import { EntityStatus, PageType } from '../../../../generated/entity/data/page';
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import { hasWrittenText } from '../ArticlePage/ArticlePage.utils';

const IS_UNPROCESSED = { term: { entityStatus: EntityStatus.Unprocessed } };
const IS_QUICK_LINK = { term: { pageType: PageType.QuickLink } };
// `exists` also finds an empty text; this asks for at least one word.
const HAS_TEXT = { wildcard: { description: { value: '?*' } } };

/**
 * The status the list shows. An article no workflow has looked at says what its own page says:
 * approved once its text is published, and a draft before that.
 */
export const getArticleStatus = ({
  description,
  entityStatus = EntityStatus.Unprocessed,
}: Pick<KnowledgePage, 'description' | 'entityStatus'>): EntityStatus => {
  const unprocessed = hasWrittenText(description)
    ? EntityStatus.Approved
    : EntityStatus.Draft;

  return entityStatus === EntityStatus.Unprocessed ? unprocessed : entityStatus;
};

const getStatusClauses = (status: EntityStatus): object[] => {
  const own = { term: { entityStatus: status } };
  const unprocessed: Partial<Record<EntityStatus, object>> = {
    [EntityStatus.Approved]: { bool: { must: [IS_UNPROCESSED, HAS_TEXT] } },
    [EntityStatus.Draft]: {
      bool: { must: [IS_UNPROCESSED], must_not: [HAS_TEXT] },
    },
  };

  return [own, unprocessed[status] ?? []].flat();
};

/** Finds the articles that show one of the statuses, which a quick link never does. */
export const getArticleStatusFilter = (statuses: EntityStatus[]) =>
  statuses.length > 0
    ? {
        query: {
          bool: {
            must: [{ bool: { should: statuses.flatMap(getStatusClauses) } }],
            must_not: [IS_QUICK_LINK],
          },
        },
      }
    : undefined;
