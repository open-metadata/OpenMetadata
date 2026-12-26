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
  ArticleOffline,
  ArticleSaved,
} from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';
import { FC, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { formatDateTime } from '../../../../utils/date-time/DateTimeUtils';
import { ARTICLE_BUTTON, ARTICLE_STYLES } from './ArticlePage.styles';
import { ArticleSaveStatus } from './ArticlePage.types';
import { DraftSaveState } from './draftSync.types';

interface SaveStatusProps {
  status: ArticleSaveStatus;
  onRetry: () => void;
  onOpenHistory: () => void;
}

const LABEL_KEYS = {
  saved: 'label.saved',
  saving: 'label.saving-ellipsis',
  offline: 'label.offline-kept-on-this-device',
  refused: 'label.not-saved',
  failed: 'label.not-saved',
  conflict: 'label.two-edits-to-the-same-text',
} as const;

const EXPLANATION_KEYS = {
  saved: 'message.article-saved-at',
  saving: 'message.article-saving',
  offline: 'message.article-offline',
  refused: 'message.article-not-saved',
  failed: 'message.article-save-failed',
  conflict: 'message.article-two-edits',
} as const;

interface SaveStatusKeys {
  label: string;
  explanation: string;
}

/** What to say while the only copy of new text is the open page. */
const NOT_KEPT_KEYS: Partial<Record<DraftSaveState, SaveStatusKeys>> = {
  saving: {
    label: 'label.saving-ellipsis',
    explanation: 'message.article-only-in-this-page',
  },
  offline: {
    label: 'label.offline-not-saved',
    explanation: 'message.article-only-in-this-page',
  },
  failed: {
    label: 'label.not-saved',
    explanation: 'message.article-only-in-this-page',
  },
};

const ALL_PUBLISHED_KEYS: SaveStatusKeys = {
  label: 'label.saved',
  explanation: 'message.article-all-published',
};

const getKeys = ({
  state,
  isKeptOnDevice,
  hasDraft,
}: ArticleSaveStatus): SaveStatusKeys => {
  if (state === 'saved' && !hasDraft) {
    return ALL_PUBLISHED_KEYS;
  }
  const notKept = isKeptOnDevice ? undefined : NOT_KEPT_KEYS[state];

  return (
    notKept ?? {
      label: LABEL_KEYS[state],
      explanation: EXPLANATION_KEYS[state],
    }
  );
};

/** The saved state beside the breadcrumb; opening it explains where the text is. */
const SaveStatus: FC<SaveStatusProps> = ({
  status,
  onRetry,
  onOpenHistory,
}) => {
  const { t } = useTranslation();
  const [isOpen, setIsOpen] = useState(false);
  const keys = getKeys(status);
  const isUnsent = ['offline', 'refused', 'failed'].includes(status.state);
  const needsAttention = isUnsent || status.state === 'conflict';
  const Icon = isUnsent ? ArticleOffline : ArticleSaved;

  return (
    <div className="tw:relative">
      <button
        aria-expanded={isOpen}
        className={classNames(
          ARTICLE_BUTTON.quietSmall,
          'tw:font-normal',
          !needsAttention && 'tw:text-article-text-muted'
        )}
        data-testid="article-save-status"
        type="button"
        onClick={() => setIsOpen((previous) => !previous)}>
        <Icon size={17} />
        <output>{t(keys.label)}</output>
      </button>
      {isOpen && (
        <div
          className={classNames(
            ARTICLE_STYLES.menu,
            'tw:top-[38px] tw:left-0 tw:w-[300px] tw:px-[15px] tw:py-3.5'
          )}>
          <p className={ARTICLE_STYLES.paragraph}>
            {t(keys.explanation, {
              time: formatDateTime(status.savedAt),
            })}
          </p>
          <div className="tw:mt-[11px] tw:flex tw:items-center tw:gap-2">
            {isUnsent && (
              <button
                className={ARTICLE_BUTTON.mainSmall}
                type="button"
                onClick={onRetry}>
                {t('label.try-again')}
              </button>
            )}
            <button
              className={ARTICLE_BUTTON.neutralSmall}
              type="button"
              onClick={onOpenHistory}>
              {t('label.version-history')}
            </button>
          </div>
        </div>
      )}
    </div>
  );
};

export default SaveStatus;
