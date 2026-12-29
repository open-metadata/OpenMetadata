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
import { useTranslation } from 'react-i18next';
import { ARTICLE_BUTTON } from './ArticlePage.styles';

interface PublishArticleProps {
  /** The version publishing creates. */
  version: string;
  isBlocked: boolean;
  onPublish: () => Promise<void>;
}

const PublishArticle: FC<PublishArticleProps> = ({
  version,
  isBlocked,
  onPublish,
}) => {
  const { t } = useTranslation();
  const [isPublishing, setIsPublishing] = useState(false);

  const publish = async () => {
    setIsPublishing(true);
    await onPublish();
    setIsPublishing(false);
  };

  return (
    <button
      className={ARTICLE_BUTTON.main}
      data-testid="publish-article"
      disabled={isBlocked || isPublishing}
      type="button"
      onClick={publish}>
      {t('label.publish-version', { version })}
    </button>
  );
};

export default PublishArticle;
