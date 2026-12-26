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

import { TFunction } from 'i18next';
import { EntityType } from '../../../../enums/entity.enum';
import {
  InlineReview,
  Status,
} from '../../../../generated/entity/feed/inlineReview';
import { EntityReference } from '../../../../generated/entity/type';
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import contextCenterClassBase from '../../../../utils/ContextCenterClassBase';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { ArticleCrumb, ArticleMode } from './ArticlePage.types';

const VERSION_STEP = 0.1;
const EMPTY_TEXTS = new Set(['', '<p></p>']);

/** Any markup other than an empty paragraph, such as an image, counts as written. */
export const hasWrittenText = (text = ''): boolean =>
  !EMPTY_TEXTS.has(text.trim());

/** The first letters of the first and last word of a name. */
export const getInitials = (name: string): string => {
  const words = name.split(/[\s._-]+/).filter(Boolean);
  const last = words.length > 1 ? words.at(-1) : undefined;

  return `${words.at(0)?.[0] ?? ''}${last?.[0] ?? ''}`.toUpperCase();
};

/** The first name, and how many more there are. */
export const getFirstName = ([first, ...more]: string[]): string | undefined =>
  more.length > 0 ? `${first} +${more.length}` : first;

export const formatVersion = (version: number): string => version.toFixed(1);

/** Publishing always makes a minor version. */
export const getNextVersion = (version: number): string =>
  formatVersion(version + VERSION_STEP);

/** The version publishing would create; unset when there is no draft to publish. */
export const getPublishableVersion = (
  version: number,
  hasDraft: boolean
): string | undefined => (hasDraft ? getNextVersion(version) : undefined);

export const getVersionLabel = (
  t: TFunction,
  {
    version,
    viewedVersion,
    canPublish,
    isPublishedBehindDraft,
  }: {
    version: string;
    viewedVersion?: string;
    canPublish: boolean;
    isPublishedBehindDraft: boolean;
  }
): string => {
  if (viewedVersion) {
    return t('message.viewing-version-read-only', { version: viewedVersion });
  }

  const untilPublished = canPublish
    ? 'message.agents-read-version-until-publish'
    : 'message.agents-read-version-until-published';

  return t(isPublishedBehindDraft ? untilPublished : 'label.version-short', {
    version,
  });
};

/** The suggestions accepted since the draft was started. */
export const countAccepted = (
  reviews: InlineReview[],
  draftStartedAt?: number
): number =>
  draftStartedAt === undefined
    ? 0
    : reviews.filter(
        ({ status, decidedAt = 0 }) =>
          status === Status.Accepted && decidedAt >= draftStartedAt
      ).length;

/** What the article is about. The server links an article about nothing to the organization, a team. */
export const getDataAssets = ({
  relatedEntities = [],
}: Pick<KnowledgePage, 'relatedEntities'>): EntityReference[] =>
  relatedEntities.filter(
    ({ type }) => type !== EntityType.TEAM && type !== EntityType.USER
  );

/** Articles, then the parent the article is in, if the reader can open that parent. */
export const getArticleCrumbs = (
  t: TFunction,
  { parent }: Pick<KnowledgePage, 'parent'>
): ArticleCrumb[] => {
  const crumbs: ArticleCrumb[] = [
    {
      key: 'articles',
      label: t('label.article-plural'),
      href: contextCenterClassBase.getArticlesListPath(),
    },
  ];
  if (parent?.fullyQualifiedName) {
    crumbs.push({
      key: parent.id,
      label: getEntityName(parent),
      href: contextCenterClassBase.getArticlePath(parent.fullyQualifiedName),
      isParentArticle: true,
    });
  }

  return crumbs;
};

/** Whether the text takes typing, as a change or as a suggestion. */
export const canType = (mode: ArticleMode): boolean =>
  mode === 'editing' || mode === 'suggesting';
