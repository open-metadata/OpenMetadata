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
import type { Editor } from '@tiptap/core';
import { FC, useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import ComparedText from './ComparedText';
import { compareDocuments } from './documentDiff.utils';
import { VersionCompare } from './useVersions';
import { ArticleVersion, toDocument } from './versions.utils';

interface VersionTextProps {
  /** The editor of the article as it is now. */
  editor: Editor;
  version: ArticleVersion;
  compare: VersionCompare;
}

/** An older text to read, with what it changed, or what changed since, marked in it. */
const VersionText: FC<VersionTextProps> = ({ editor, version, compare }) => {
  const { t } = useTranslation();
  const comparison = useMemo(() => {
    const { schema, doc: now } = editor.state;
    const text = toDocument(schema, version.text);
    const { previousText } = version;
    const previous =
      previousText === undefined ? undefined : toDocument(schema, previousText);

    return compare === 'now'
      ? compareDocuments(text, now)
      : compareDocuments(previous, text);
  }, [compare, editor, version]);

  return (
    <ComparedText
      comparison={comparison}
      data-testid="version-text"
      key={`${version.version} ${compare}`}
      label={t('label.content')}
    />
  );
};

export default VersionText;
