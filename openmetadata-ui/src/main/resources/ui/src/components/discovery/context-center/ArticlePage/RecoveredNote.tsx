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
import { ArticleClose } from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import { FC } from 'react';
import { useTranslation } from 'react-i18next';
import { formatDateTime } from '../../../../utils/date-time/DateTimeUtils';
import { showErrorToast } from '../../../../utils/ToastUtils';
import { ARTICLE_BUTTON, ARTICLE_STYLES } from './ArticlePage.styles';
import { DraftSync } from './draftSync.utils';

/** Says that text typed on an earlier visit is back, and lets the person drop it. */
const RecoveredNote: FC<{ typedAt: number; sync: DraftSync }> = ({
  typedAt,
  sync,
}) => {
  const { t } = useTranslation();
  const discard = () =>
    void sync
      .discardRecovered()
      .catch((error) => showErrorToast(error as AxiosError));

  return (
    <div className={ARTICLE_STYLES.note} data-testid="recovered-note">
      <output className="tw:flex-[1_1_300px]">
        {t('message.unsent-draft-is-back', { time: formatDateTime(typedAt) })}
      </output>
      <button
        className={ARTICLE_BUTTON.neutralSmall}
        type="button"
        onClick={discard}>
        {t('label.discard-draft')}
      </button>
      <button
        aria-label={t('label.dismiss')}
        className={ARTICLE_BUTTON.iconSmall}
        type="button"
        onClick={() => sync.dismissRecovered()}>
        <ArticleClose size={15} />
      </button>
    </div>
  );
};

export default RecoveredNote;
