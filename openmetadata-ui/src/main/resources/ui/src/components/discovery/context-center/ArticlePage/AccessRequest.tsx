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
  ArticleLock,
} from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import { FC, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import { MAX_ACCESS_REASON_LENGTH } from '../../../../constants/ContextCenter.constants';
import { requestArticleAccess } from '../../../../rest/knowledgeCenterAPI';
import contextCenterClassBase from '../../../../utils/ContextCenterClassBase';
import { showErrorToast } from '../../../../utils/ToastUtils';
import { ACCESS_REQUEST_STYLES, ARTICLE_BUTTON } from './ArticlePage.styles';

/** Stands in for an article the person may not open: says so without naming it, and asks its owners. */
const AccessRequest: FC<{ fqn: string }> = ({ fqn }) => {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const [reason, setReason] = useState('');
  const [progress, setProgress] = useState<'asking' | 'sending' | 'sent'>(
    'asking'
  );

  const send = async () => {
    setProgress('sending');
    try {
      await requestArticleAccess(fqn, reason.trim());
      setProgress('sent');
    } catch (error) {
      showErrorToast(error as AxiosError);
      setProgress('asking');
    }
  };

  return (
    <section className={ACCESS_REQUEST_STYLES.page}>
      <div className="tw:w-full tw:max-w-[430px]">
        <span className={ACCESS_REQUEST_STYLES.icon}>
          <ArticleLock aria-hidden="true" size={22} />
        </span>
        <h1 className={ACCESS_REQUEST_STYLES.title}>
          {t('message.article-blocked')}
        </h1>
        <p className={ACCESS_REQUEST_STYLES.text}>
          {t('message.article-blocked-description')}
        </p>
        {progress === 'sent' ? (
          <output className={ACCESS_REQUEST_STYLES.sent}>
            <ArticleCheck aria-hidden="true" size={17} />
            {t('message.access-request-sent')}
          </output>
        ) : (
          <>
            <textarea
              aria-label={t('label.why-you-need-access')}
              className={ACCESS_REQUEST_STYLES.reason}
              maxLength={MAX_ACCESS_REASON_LENGTH}
              placeholder={t('message.why-do-you-need-it')}
              rows={3}
              value={reason}
              onChange={(event) => setReason(event.target.value)}
            />
            <div className="tw:flex tw:items-center tw:gap-2">
              <button
                className={ARTICLE_BUTTON.main}
                disabled={!reason.trim() || progress === 'sending'}
                type="button"
                onClick={send}>
                {t('label.request-access')}
              </button>
              <button
                className={ARTICLE_BUTTON.neutral}
                type="button"
                onClick={() =>
                  navigate(contextCenterClassBase.getArticlesListPath())
                }>
                {t('label.back-to-your-articles')}
              </button>
            </div>
          </>
        )}
      </div>
    </section>
  );
};

export default AccessRequest;
