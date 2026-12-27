/*
 *  Copyright 2024 Collate.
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

import { useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { PreviewRendererProps } from './FilePreviewer.types';
import HtmlDocument from './HtmlDocument';
import { readMarkdownFile } from './htmlDocument.utils';
import { usePreviewText } from './usePreviewText';

const MarkdownRenderer = ({ content }: PreviewRendererProps) => {
  const { t } = useTranslation();
  const { text, isTruncated } = usePreviewText(content);
  const html = useMemo(() => readMarkdownFile(text), [text]);

  return (
    <div className="tw:p-4" data-testid="markdown-preview">
      <HtmlDocument html={html} variant="text" />
      {isTruncated && (
        <div className="tw:text-center tw:text-sm tw:text-secondary">
          {t('message.file-preview-text-truncated')}
        </div>
      )}
    </div>
  );
};

export default MarkdownRenderer;
