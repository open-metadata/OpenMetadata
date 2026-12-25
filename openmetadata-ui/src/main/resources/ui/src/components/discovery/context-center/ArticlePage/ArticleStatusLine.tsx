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
  ArticleCheck,
  ArticleDataAsset,
  ArticleLock,
  ArticleOwner,
} from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';
import { FC } from 'react';
import { useTranslation } from 'react-i18next';
import { ARTICLE_STYLES, ARTICLE_TAG } from './ArticlePage.styles';
import { getVersionLabel } from './ArticlePage.utils';

interface ArticleStatusLineProps {
  hasDraft: boolean;
  /** Whether readers and agents have a version to read. */
  isPublished: boolean;
  acceptedCount: number;
  version: string;
  /** Set while an older version is on screen. */
  viewedVersion?: string;
  domainNames: string;
  ownerNames: string;
  assetCount: number;
  areDetailsOpen: boolean;
  onDetailsToggle: () => void;
}

const StatusTag: FC<
  Pick<ArticleStatusLineProps, 'acceptedCount' | 'hasDraft'>
> = ({ acceptedCount, hasDraft }) => {
  const { t } = useTranslation();

  if (!hasDraft) {
    return (
      <span className={ARTICLE_TAG.approved}>
        <ArticleCheck size={13} />
        {t('label.approved')}
      </span>
    );
  }

  return (
    <span className={ARTICLE_TAG.info}>
      {acceptedCount > 0
        ? t('label.draft-with-accepted-count', { count: acceptedCount })
        : t('label.draft')}
    </span>
  );
};

/** What the article is right now, on one line under the title. */
const ArticleStatusLine: FC<ArticleStatusLineProps> = ({
  hasDraft,
  isPublished,
  acceptedCount,
  version,
  viewedVersion,
  domainNames,
  ownerNames,
  assetCount,
  areDetailsOpen,
  onDetailsToggle,
}) => {
  const { t } = useTranslation();
  const versionLabel = getVersionLabel(t, {
    version,
    viewedVersion,
    isPublishedBehindDraft: hasDraft && isPublished,
  });

  return (
    <div className={ARTICLE_STYLES.statusLine} data-testid="article-status">
      {!viewedVersion && (
        <StatusTag acceptedCount={acceptedCount} hasDraft={hasDraft} />
      )}
      <span>{versionLabel}</span>
      <span className={ARTICLE_STYLES.fact}>
        <ArticleLock size={15} />
        {domainNames
          ? t('label.only-visible-to', { name: domainNames })
          : t('label.everyone')}
      </span>
      {ownerNames && (
        <span className={ARTICLE_STYLES.fact}>
          <ArticleOwner size={15} />
          {ownerNames}
        </span>
      )}
      <span className={ARTICLE_STYLES.fact}>
        <ArticleDataAsset size={15} />
        {t('label.data-asset-with-count', { count: assetCount })}
      </span>
      <button
        aria-expanded={areDetailsOpen}
        className={classNames(
          ARTICLE_STYLES.textButton,
          'tw:font-medium tw:text-article-brand'
        )}
        type="button"
        onClick={onDetailsToggle}>
        {areDetailsOpen ? t('label.hide-details') : t('label.detail-plural')}
      </button>
    </div>
  );
};

export default ArticleStatusLine;
