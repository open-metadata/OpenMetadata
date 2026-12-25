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
import { FC, useMemo } from 'react';
import { Schema } from '@tiptap/pm/model';
import { useTranslation } from 'react-i18next';
import { HISTORY_STYLES } from './ArticlePage.styles';
import { compareDocuments } from './documentDiff.utils';
import { useVersionAuthor } from './useVersionAuthor';
import {
  ArticleVersion,
  summarizeDetails,
  summarizeText,
  toDocument,
} from './versions.utils';

interface VersionRowProps {
  schema: Schema;
  version: ArticleVersion;
  /** Whether this is the text agents get. */
  isRead: boolean;
  isSelected: boolean;
  onSelect: (version: ArticleVersion) => void;
}

/** One version in the history. One that left the text alone is a line that opens nothing. */
const VersionRow: FC<VersionRowProps> = ({
  schema,
  version,
  isRead,
  isSelected,
  onSelect,
}) => {
  const { t } = useTranslation();
  const author = useVersionAuthor(version);
  const summary = useMemo(() => {
    const { hasNewText, previousText, text } = version;
    if (!hasNewText) {
      return summarizeDetails(t, version);
    }

    return previousText === undefined
      ? t('message.created-the-article')
      : summarizeText(
          t,
          compareDocuments(
            toDocument(schema, previousText),
            toDocument(schema, text)
          )
        );
  }, [schema, t, version]);

  if (!version.hasNewText) {
    return (
      <div className={HISTORY_STYLES.details}>
        {summary}. {author}
      </div>
    );
  }

  return (
    <button
      aria-pressed={isSelected}
      className={isSelected ? HISTORY_STYLES.rowOn : HISTORY_STYLES.row}
      type="button"
      onClick={() => onSelect(version)}>
      <span className="tw:flex tw:items-center tw:gap-2">
        <span className="tw:font-semibold">
          {t('label.version-short', { version: version.version })}
        </span>
        {isRead && (
          <span className={HISTORY_STYLES.read}>
            {t('label.agents-read-this')}
          </span>
        )}
      </span>
      <span className={HISTORY_STYLES.summary}>{summary}</span>
      <span className={HISTORY_STYLES.author}>{author}</span>
    </button>
  );
};

export default VersionRow;
