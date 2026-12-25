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

import { FC, useState } from 'react';
import { CREATE_PAGE_HASH } from '../../../../constants/constants';
import { EntityReference } from '../../../../generated/entity/type';
import useCustomLocation from '../../../../hooks/useCustomLocation/useCustomLocation';
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import ArchivedNote from './ArchivedNote';
import ArticleDetails from './ArticleDetails';
import {
  formatVersion,
  getDataAssets,
  hasWrittenText,
} from './ArticlePage.utils';
import { ArticleSocialActions } from './ArticlePage.types';
import ArticleSocial from './ArticleSocial';
import ArticleStatusLine from './ArticleStatusLine';
import ArticleTitle from './ArticleTitle';

interface ArticleHeadingProps {
  article: KnowledgePage;
  title: string;
  hasDraft: boolean;
  /** The suggestions that were accepted into the draft. */
  acceptedCount: number;
  canEditTitle: boolean;
  canRestore: boolean;
  social: ArticleSocialActions;
  /** Set while an older version is on screen. */
  viewedVersion?: string;
  onRestored: () => void;
  onTitleChange: (title: string) => void;
}

const joinNames = (references: EntityReference[] = []) =>
  references.map(getEntityName).join(', ');

const focusFirstBlock = () =>
  document
    .querySelector<HTMLElement>('[data-testid="article-body"] > *')
    ?.focus();

/** The title, what the article is right now, and its details when they are open. */
const ArticleHeading: FC<ArticleHeadingProps> = ({
  article,
  title,
  hasDraft,
  acceptedCount,
  canEditTitle,
  canRestore,
  social,
  viewedVersion,
  onRestored,
  onTitleChange,
}) => {
  const { hash } = useCustomLocation();
  const [areDetailsOpen, setAreDetailsOpen] = useState(false);
  const isPublished = hasWrittenText(article.description);

  return (
    <>
      <ArticleTitle
        isNew={hash.slice(1) === CREATE_PAGE_HASH}
        isReadOnly={!canEditTitle}
        value={title}
        onChange={onTitleChange}
        onLeave={focusFirstBlock}
      />
      <div className="tw:mt-3 tw:mb-[22px]">
        <ArticleStatusLine
          acceptedCount={acceptedCount}
          areDetailsOpen={areDetailsOpen}
          assetCount={getDataAssets(article).length}
          domainNames={joinNames(article.domains)}
          hasDraft={hasDraft || !isPublished}
          isPublished={isPublished}
          ownerNames={joinNames(article.owners)}
          version={formatVersion(article.version)}
          viewedVersion={viewedVersion}
          onDetailsToggle={() => setAreDetailsOpen((isOpen) => !isOpen)}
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
        {areDetailsOpen && <ArticleDetails article={article} />}
      </div>
    </>
  );
};

export default ArticleHeading;
