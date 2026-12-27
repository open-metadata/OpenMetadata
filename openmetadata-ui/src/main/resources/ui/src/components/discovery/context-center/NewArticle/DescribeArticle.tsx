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

import { ArticleAgent } from '@openmetadata/ui-core-components/icons';
import { FC, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { draftArticle } from '../../../../rest/articleStartAPI';
import {
  ARTICLE_BUTTON,
  ARTICLE_STYLES,
} from '../ArticlePage/ArticlePage.styles';
import { MAX_BRIEF_LENGTH } from './NewArticle.constants';
import { NEW_ARTICLE_STYLES } from './NewArticle.styles';
import { ArticleSource } from './NewArticle.types';

interface DescribeArticleProps {
  isDisabled: boolean;
  onStart: (getSource: () => Promise<ArticleSource>) => Promise<void>;
}

/** Says what an article is about, for an agent to write its first draft. */
const DescribeArticle: FC<DescribeArticleProps> = ({ isDisabled, onStart }) => {
  const { t } = useTranslation();
  const [brief, setBrief] = useState('');
  const [isDrafting, setIsDrafting] = useState(false);

  const draft = async () => {
    setIsDrafting(true);
    await onStart(async () => {
      const { title, markdown } = await draftArticle({ brief: brief.trim() });

      return { title, text: markdown, format: 'markdown' };
    });
    setIsDrafting(false);
  };

  return (
    <div className={NEW_ARTICLE_STYLES.brief}>
      <textarea
        aria-label={t('label.describe-the-article')}
        className={NEW_ARTICLE_STYLES.briefText}
        maxLength={MAX_BRIEF_LENGTH}
        placeholder={t('message.describe-the-article')}
        rows={2}
        value={brief}
        onChange={(event) => setBrief(event.target.value)}
      />
      <div className={NEW_ARTICLE_STYLES.briefActions}>
        <span className={ARTICLE_STYLES.meta}>
          {t('message.draft-cites-its-sources')}
        </span>
        <button
          className={`${ARTICLE_BUTTON.main} tw:ml-auto`}
          disabled={isDisabled || !brief.trim()}
          type="button"
          onClick={draft}>
          <ArticleAgent size={16} />
          {isDrafting ? t('label.drafting') : t('label.draft-it')}
        </button>
      </div>
    </div>
  );
};

export default DescribeArticle;
