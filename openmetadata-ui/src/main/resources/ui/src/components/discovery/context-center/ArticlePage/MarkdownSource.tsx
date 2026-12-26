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
import { FC, useEffect } from 'react';
import { useTranslation } from 'react-i18next';
import { CreateInlineReview } from '../../../../generated/api/feed/createInlineReview';
import { InlineReview } from '../../../../generated/entity/feed/inlineReview';
import { MarkdownError } from './articleMarkdown.types';
import { MARKDOWN_PANEL } from './ArticlePage.styles';
import { useMarkdownSource } from './useMarkdownSource';

interface MarkdownSourceProps {
  editor: Editor;
  frontMatter: string;
  isReadOnly: boolean;
  reviews: InlineReview[];
  onAddReview: (request: CreateInlineReview) => Promise<unknown>;
  /** Tells the panel what its Copy button copies. */
  onSourceChange: (source: string) => void;
}

const ERROR_KEYS: Record<MarkdownError['problem'], string> = {
  'not-closed': 'message.markdown-line-not-closed',
  'not-in-catalog': 'message.markdown-line-not-in-catalog',
  'unknown-block': 'message.markdown-line-unknown-block',
};

/** The working text as Markdown, with open comments and suggestions. */
const MarkdownSource: FC<MarkdownSourceProps> = ({
  editor,
  frontMatter,
  isReadOnly,
  reviews,
  onAddReview,
  onSourceChange,
}) => {
  const { t } = useTranslation();
  const { source, errors, change, finish } = useMarkdownSource({
    editor,
    frontMatter,
    reviews,
    onAddReview,
  });

  useEffect(() => onSourceChange(source), [onSourceChange, source]);

  return (
    <>
      <textarea
        aria-describedby="markdown-source-note"
        aria-label={t('label.markdown-source')}
        className={MARKDOWN_PANEL.source}
        readOnly={isReadOnly}
        spellCheck={false}
        value={source}
        onBlur={() => void finish()}
        onChange={(event) => change(event.target.value)}
      />
      <div
        aria-live="polite"
        className={MARKDOWN_PANEL.note}
        id="markdown-source-note">
        {errors.length > 0 ? (
          <span className="tw:text-article-removed-text">
            {errors
              .map(({ line, problem, name }) =>
                t(ERROR_KEYS[problem], { line, name })
              )
              .join('. ')}
          </span>
        ) : (
          t('message.markdown-edits-change-article')
        )}
      </div>
    </>
  );
};

export default MarkdownSource;
