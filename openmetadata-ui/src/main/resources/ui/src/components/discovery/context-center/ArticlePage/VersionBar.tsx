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
import { ArticleExpand } from '@openmetadata/ui-core-components/icons';
import { FC } from 'react';
import { useTranslation } from 'react-i18next';
import {
  ARTICLE_BUTTON,
  ARTICLE_SELECT,
  HISTORY_STYLES,
} from './ArticlePage.styles';
import { useVersionAuthor } from './useVersionAuthor';
import { VersionCompare } from './useVersions';
import { ArticleVersion } from './versions.utils';

interface VersionBarProps {
  version: ArticleVersion;
  compare: VersionCompare;
  onCompareChange: (compare: VersionCompare) => void;
  onBack: () => void;
  /** Unset for someone who may not edit the article. */
  onRestore?: () => void;
}

/** Says which older version is on screen, above it. */
const VersionBar: FC<VersionBarProps> = ({
  version,
  compare,
  onCompareChange,
  onBack,
  onRestore,
}) => {
  const { t } = useTranslation();
  const author = useVersionAuthor(version);

  return (
    <section
      aria-label={t('label.version')}
      className={HISTORY_STYLES.bar}
      data-testid="version-bar">
      <span className="tw:font-semibold">
        {t('label.version-short', { version: version.version })}
      </span>
      <span className={HISTORY_STYLES.barAuthor}>{author}</span>
      <span className="tw:flex-1" />
      <span className={ARTICLE_SELECT.frame}>
        <select
          aria-label={t('label.compare')}
          className={ARTICLE_SELECT.control}
          value={compare}
          onChange={(event) =>
            onCompareChange(event.target.value as VersionCompare)
          }>
          <option value="previous">
            {t('label.what-this-version-changed')}
          </option>
          <option value="now">{t('label.what-changed-since-then')}</option>
        </select>
        <ArticleExpand className={ARTICLE_SELECT.arrow} size={12} />
      </span>
      <button
        className={ARTICLE_BUTTON.neutralSmall}
        type="button"
        onClick={onBack}>
        {t('label.back-to-now')}
      </button>
      {onRestore && (
        <button
          className={ARTICLE_BUTTON.mainSmall}
          type="button"
          onClick={onRestore}>
          {t('label.restore-as-draft')}
        </button>
      )}
    </section>
  );
};

export default VersionBar;
