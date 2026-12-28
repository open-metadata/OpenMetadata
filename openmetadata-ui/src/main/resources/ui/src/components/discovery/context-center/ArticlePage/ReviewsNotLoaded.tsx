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
import { FC } from 'react';
import { useTranslation } from 'react-i18next';
import { ARTICLE_BUTTON, NO_REVIEWS_STYLES } from './ArticlePage.styles';

interface ReviewsNotLoadedProps {
  onRetry: () => void;
}

/** Says that there may be comments, instead of inviting the reader to write the first one. */
const ReviewsNotLoaded: FC<ReviewsNotLoadedProps> = ({ onRetry }) => {
  const { t } = useTranslation();

  return (
    <div className={NO_REVIEWS_STYLES.notLoaded} role="alert">
      <p className={NO_REVIEWS_STYLES.notLoadedText}>
        {t('message.comments-not-loaded')}
      </p>
      <button
        className={ARTICLE_BUTTON.neutralSmall}
        type="button"
        onClick={onRetry}>
        {t('label.retry')}
      </button>
    </div>
  );
};

export default ReviewsNotLoaded;
