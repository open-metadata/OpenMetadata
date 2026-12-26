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
  ArticleArchived,
  ArticleRestore,
} from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import { FC, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { restoreKnowledgePage } from '../../../../rest/knowledgeCenterAPI';
import { refreshArticleCountAndMenu } from '../../../../utils/ContextCenterPureUtils';
import { showErrorToast, showSuccessToast } from '../../../../utils/ToastUtils';
import { ARTICLE_BUTTON, ARTICLE_STYLES } from './ArticlePage.styles';

interface ArchivedNoteProps {
  articleId: string;
  canRestore: boolean;
  onRestored: () => void;
}

/** Says that nobody reads this article any more, and brings it back. */
const ArchivedNote: FC<ArchivedNoteProps> = ({
  articleId,
  canRestore,
  onRestored,
}) => {
  const { t } = useTranslation();
  const [isRestoring, setIsRestoring] = useState(false);

  const restore = async () => {
    setIsRestoring(true);
    try {
      await restoreKnowledgePage(articleId);
      refreshArticleCountAndMenu();
      showSuccessToast(t('label.restored'));
      onRestored();
    } catch (error) {
      showErrorToast(error as AxiosError);
      setIsRestoring(false);
    }
  };

  return (
    <div className={ARTICLE_STYLES.archived} data-testid="article-archived">
      <ArticleArchived size={18} />
      <span className="tw:flex-[1_1_260px]">
        {t('message.article-is-in-archive')}
      </span>
      {canRestore && (
        <button
          className={ARTICLE_BUTTON.neutralSmall}
          disabled={isRestoring}
          type="button"
          onClick={restore}>
          <ArticleRestore size={15} />
          {t('label.restore')}
        </button>
      )}
    </div>
  );
};

export default ArchivedNote;
