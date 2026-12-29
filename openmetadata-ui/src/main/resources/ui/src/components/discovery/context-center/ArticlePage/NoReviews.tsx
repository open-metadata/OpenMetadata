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
  ArticleAgent,
  ArticleComment,
} from '@openmetadata/ui-core-components/icons';
import { FC } from 'react';
import { useTranslation } from 'react-i18next';
import { NO_REVIEWS_STYLES } from './ArticlePage.styles';
import { ComposeOnArticle } from './useArticleComment';
import { useReviewAgent } from './useReviewAgent';

interface NoReviewsProps {
  /** The agent answers with suggestions, so only for someone who may suggest too. */
  canAskAgent: boolean;
  /** Starts a comment on the whole article; unset for someone who only reads. */
  onCompose?: ComposeOnArticle;
}

/** What the comments column says and offers while nobody has commented. */
const NoReviews: FC<NoReviewsProps> = ({ canAskAgent, onCompose }) => {
  const { t } = useTranslation();
  const agent = useReviewAgent();

  if (!onCompose) {
    return (
      <div className={NO_REVIEWS_STYLES.frame} data-testid="no-reviews">
        <h2 className={NO_REVIEWS_STYLES.title}>{t('label.no-comments')}</h2>
        <p className={NO_REVIEWS_STYLES.text}>
          {t('message.nobody-commented-on-article')}
        </p>
      </div>
    );
  }

  return (
    <div className={NO_REVIEWS_STYLES.frame} data-testid="no-reviews">
      <h2 className={NO_REVIEWS_STYLES.title}>
        {t('label.start-the-discussion')}
      </h2>
      <p className={NO_REVIEWS_STYLES.text}>
        {t('message.select-text-to-comment-or-suggest')}
      </p>
      <div className={NO_REVIEWS_STYLES.actions}>
        <button
          className={NO_REVIEWS_STYLES.action}
          type="button"
          onClick={() => onCompose('comment')}>
          <span className={NO_REVIEWS_STYLES.actionIcon}>
            <ArticleComment size={17} />
          </span>
          <span>
            <span className={NO_REVIEWS_STYLES.actionName}>
              {t('label.comment-on-the-article')}
            </span>
            <span className={NO_REVIEWS_STYLES.actionHint}>
              {t('message.feedback-on-whole-page')}
            </span>
          </span>
        </button>
        {canAskAgent && agent && (
          <button
            className={NO_REVIEWS_STYLES.action}
            type="button"
            onClick={() => onCompose('ask')}>
            <span className={NO_REVIEWS_STYLES.actionIcon}>
              <ArticleAgent size={17} />
            </span>
            <span>
              <span className={NO_REVIEWS_STYLES.actionName}>
                {t('label.ask-agent-to-review')}
              </span>
              <span className={NO_REVIEWS_STYLES.actionHint}>
                {t('message.finds-gaps-and-outdated-facts')}
              </span>
            </span>
          </button>
        )}
      </div>
    </div>
  );
};

export default NoReviews;
