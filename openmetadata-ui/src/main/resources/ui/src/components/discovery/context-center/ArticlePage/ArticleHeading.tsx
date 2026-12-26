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

import { FC, lazy, useState } from 'react';
import { CREATE_PAGE_HASH } from '../../../../constants/constants';
import { EntityReference } from '../../../../generated/entity/type';
import useCustomLocation from '../../../../hooks/useCustomLocation/useCustomLocation';
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import withSuspenseFallback from '../../../AppRouter/withSuspenseFallback';
import ArchivedNote from './ArchivedNote';
import {
  formatVersion,
  getDataAssets,
  hasWrittenText,
} from './ArticlePage.utils';
import { ArticleChange, ArticleSocialActions } from './ArticlePage.types';
import ArticleSocial from './ArticleSocial';
import ArticleStatus from './ArticleStatus';
import ArticleStatusLine from './ArticleStatusLine';
import ArticleTitle from './ArticleTitle';

// Brings every picker of the catalog along, so it loads once the properties are opened.
const ArticleProperties = withSuspenseFallback(
  lazy(() => import('./ArticleProperties')),
  null
);

interface ArticleHeadingProps {
  article: KnowledgePage;
  title: string;
  hasDraft: boolean;
  /** Whether what this person may change can be changed now. */
  isEditing: boolean;
  /** Whether the title cannot be changed now, whoever may do so. */
  isTitleLocked: boolean;
  /** Whether nobody can set a property now: in Viewing, and on an older version. */
  arePropertiesLocked: boolean;
  /** The suggestions that were accepted into the draft. */
  acceptedCount: number;
  canEditStatus: boolean;
  canEditTitle: boolean;
  canPublish: boolean;
  canRestore: boolean;
  social: ArticleSocialActions;
  /** Set while an older version is on screen. */
  viewedVersion?: string;
  onArticleChange: ArticleChange;
  onRestored: () => void;
  onTitleChange: (title: string) => void;
}

const joinNames = (references: EntityReference[] = []) =>
  references.map(getEntityName).join(', ');

const focusFirstBlock = () =>
  document
    .querySelector<HTMLElement>('[data-testid="article-body"] > *')
    ?.focus();

/** The title, what the article is right now, and its properties when they are open. */
const ArticleHeading: FC<ArticleHeadingProps> = ({
  article,
  title,
  hasDraft,
  isEditing,
  isTitleLocked,
  arePropertiesLocked,
  acceptedCount,
  canEditStatus,
  canEditTitle,
  canPublish,
  canRestore,
  social,
  viewedVersion,
  onArticleChange,
  onRestored,
  onTitleChange,
}) => {
  const { hash } = useCustomLocation();
  const [arePropertiesOpen, setArePropertiesOpen] = useState(false);
  const isPublished = hasWrittenText(article.description);

  return (
    <>
      <ArticleTitle
        isNew={hash.slice(1) === CREATE_PAGE_HASH}
        isReadOnly={!canEditTitle || isTitleLocked}
        value={title}
        onChange={onTitleChange}
        onLeave={focusFirstBlock}
      />
      <div className="tw:mt-3 tw:mb-[22px]">
        <ArticleStatusLine
          arePropertiesOpen={arePropertiesOpen}
          assetCount={getDataAssets(article).length}
          canPublish={canPublish}
          domainNames={joinNames(article.domains)}
          hasDraft={hasDraft || !isPublished}
          isPublished={isPublished}
          ownerNames={article.owners?.map(getEntityName) ?? []}
          statusTag={
            <ArticleStatus
              acceptedCount={acceptedCount}
              article={article}
              canEdit={canEditStatus && isEditing}
              hasDraft={hasDraft || !isPublished}
              onArticleChange={onArticleChange}
            />
          }
          version={formatVersion(article.version)}
          viewedVersion={viewedVersion}
          onPropertiesToggle={() => setArePropertiesOpen((isOpen) => !isOpen)}
        />
        {article.deleted ? (
          <ArchivedNote
            articleId={article.id}
            canRestore={canRestore}
            onRestored={onRestored}
          />
        ) : (
          <ArticleSocial
            article={article}
            canVote={isPublished}
            social={social}
          />
        )}
        {arePropertiesOpen && (
          <ArticleProperties
            article={article}
            isReadOnly={arePropertiesLocked}
            onArticleChange={onArticleChange}
          />
        )}
      </div>
    </>
  );
};

export default ArticleHeading;
