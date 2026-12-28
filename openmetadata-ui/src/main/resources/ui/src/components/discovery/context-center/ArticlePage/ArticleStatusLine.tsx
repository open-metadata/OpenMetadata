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
  ArticleDataAsset,
  ArticleLock,
  ArticleOwner,
} from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';
import { FC, ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import { ARTICLE_STYLES } from './ArticlePage.styles';
import { getFirstName, getVersionLabel } from './ArticlePage.utils';

interface ArticleStatusLineProps {
  hasDraft: boolean;
  /** Whether readers and agents have a version to read. */
  isPublished: boolean;
  /** Whether this person can publish the draft, and not only wait for it. */
  canPublish: boolean;
  statusTag: ReactNode;
  version: string;
  /** Set while an older version is on screen. */
  viewedVersion?: string;
  domainNames: string;
  ownerNames: string[];
  assetCount: number;
  arePropertiesOpen: boolean;
  onPropertiesToggle: () => void;
}

/** What the article is right now, on one line under the title. */
const ArticleStatusLine: FC<ArticleStatusLineProps> = ({
  hasDraft,
  isPublished,
  canPublish,
  statusTag,
  version,
  viewedVersion,
  domainNames,
  ownerNames,
  assetCount,
  arePropertiesOpen,
  onPropertiesToggle,
}) => {
  const { t } = useTranslation();
  const versionLabel = getVersionLabel(t, {
    version,
    viewedVersion,
    canPublish,
    isPublishedBehindDraft: hasDraft && isPublished,
  });

  return (
    <div className={ARTICLE_STYLES.statusLine} data-testid="article-status">
      {!viewedVersion && statusTag}
      <span>{versionLabel}</span>
      <span className={ARTICLE_STYLES.fact}>
        <ArticleLock size={15} />
        {domainNames
          ? t('label.only-visible-to', { name: domainNames })
          : t('label.everyone')}
      </span>
      <span className={ARTICLE_STYLES.fact}>
        <ArticleOwner size={15} />
        {getFirstName(ownerNames) ?? t('label.no-owner-lowercase')}
      </span>
      <span className={ARTICLE_STYLES.fact}>
        <ArticleDataAsset size={15} />
        {t('label.data-asset-with-count', { count: assetCount })}
      </span>
      <button
        aria-expanded={arePropertiesOpen}
        className={classNames(
          ARTICLE_STYLES.textButton,
          'tw:font-medium tw:text-article-brand'
        )}
        type="button"
        onClick={onPropertiesToggle}>
        {arePropertiesOpen
          ? t('label.hide-property-plural-lowercase')
          : t('label.show-property-plural-lowercase')}
      </button>
    </div>
  );
};

export default ArticleStatusLine;
