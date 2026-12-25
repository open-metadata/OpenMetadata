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
import { Schema } from '@tiptap/pm/model';
import { FC, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  ARTICLE_BUTTON,
  HISTORY_STYLES,
  MARKDOWN_PANEL,
} from './ArticlePage.styles';
import VersionRow from './VersionRow';
import { ArticleVersion } from './versions.utils';

interface VersionHistoryPanelProps {
  schema: Schema;
  versions: ArticleVersion[];
  isError: boolean;
  hasDraft: boolean;
  viewed?: ArticleVersion;
  onView: (version: ArticleVersion) => void;
  onShowNow: () => void;
  onClose: () => void;
}

const TABS = [
  { id: 'versions', labelKey: 'label.version-plural' },
  { id: 'all', labelKey: 'label.all-changes' },
] as const;

/** Every published version of the article, newest first. */
const VersionHistoryPanel: FC<VersionHistoryPanelProps> = ({
  schema,
  versions,
  isError,
  hasDraft,
  viewed,
  onView,
  onShowNow,
  onClose,
}) => {
  const { t } = useTranslation();
  const [tab, setTab] = useState<(typeof TABS)[number]['id']>('versions');
  const read = versions.find(({ hasNewText }) => hasNewText);
  const shown =
    tab === 'all' ? versions : versions.filter(({ hasNewText }) => hasNewText);
  const matches = read
    ? t('label.matches-version', { version: read.version })
    : '';

  return (
    <aside
      aria-label={t('label.version-history')}
      className={HISTORY_STYLES.panel}>
      <div className={HISTORY_STYLES.top}>
        <h2 className={HISTORY_STYLES.heading}>{t('label.version-history')}</h2>
        <button
          aria-label={t('label.close-version-history')}
          className={`${ARTICLE_BUTTON.icon} tw:ml-auto`}
          type="button"
          onClick={onClose}>
          <ArticleClose size={17} />
        </button>
      </div>
      <div className="tw:px-4 tw:pb-2">
        <fieldset aria-label={t('label.show')} className={HISTORY_STYLES.tabs}>
          {TABS.map(({ id, labelKey }) => (
            <button
              aria-pressed={tab === id}
              className={tab === id ? MARKDOWN_PANEL.tabOn : MARKDOWN_PANEL.tab}
              key={id}
              type="button"
              onClick={() => setTab(id)}>
              {t(labelKey)}
            </button>
          ))}
        </fieldset>
      </div>
      <div className={HISTORY_STYLES.list}>
        <button
          aria-pressed={!viewed}
          className={viewed ? HISTORY_STYLES.row : HISTORY_STYLES.rowOn}
          type="button"
          onClick={onShowNow}>
          <span className="tw:block tw:font-semibold">{t('label.now')}</span>
          <span className={HISTORY_STYLES.now}>
            {hasDraft ? t('label.your-draft') : matches}
          </span>
        </button>
        {isError && (
          <div className={HISTORY_STYLES.details} role="alert">
            {t('server.unexpected-error')}
          </div>
        )}
        {shown.map((version) => (
          <VersionRow
            isRead={version === read}
            isSelected={viewed?.version === version.version}
            key={version.version}
            schema={schema}
            version={version}
            onSelect={onView}
          />
        ))}
      </div>
    </aside>
  );
};

export default VersionHistoryPanel;
