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

import { useQuery } from '@tanstack/react-query';
import { ArticleDuplicate } from '@openmetadata/ui-core-components/icons';
import type { Editor } from '@tiptap/core';
import { AxiosError } from 'axios';
import { FC, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { CreateInlineReview } from '../../../../generated/api/feed/createInlineReview';
import { InlineReview } from '../../../../generated/entity/feed/inlineReview';
import { useClipboard } from '../../../../hooks/useClipBoard';
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import { getArticleMarkdown } from '../../../../rest/contentDraftAPI';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { showErrorToast, showSuccessToast } from '../../../../utils/ToastUtils';
import { getArticleStatus } from '../ArticlesList/articleStatus.utils';
import { ARTICLE_BUTTON, MARKDOWN_PANEL } from './ArticlePage.styles';
import { formatVersion, getDataAssets } from './ArticlePage.utils';
import { writeFrontMatter } from './frontMatter.utils';
import MarkdownSource from './MarkdownSource';

interface MarkdownPanelProps {
  article: KnowledgePage;
  title: string;
  hasDraft: boolean;
  editor: Editor;
  isReadOnly: boolean;
  reviews: InlineReview[];
  onAddReview: (request: CreateInlineReview) => Promise<unknown>;
}

const TABS = [
  { id: 'source', labelKey: 'label.source' },
  { id: 'agents', labelKey: 'label.what-agents-read' },
] as const;

const getFrontMatter = (
  article: KnowledgePage,
  title: string,
  hasDraft: boolean
) =>
  writeFrontMatter({
    title,
    status: hasDraft ? 'draft' : getArticleStatus(article).toLowerCase(),
    version: formatVersion(article.version),
    owner: (article.owners ?? []).map(getEntityName).join(', '),
    assets: getDataAssets(article).map(
      ({ fullyQualifiedName, name }) => fullyQualifiedName ?? name ?? ''
    ),
  });

/** The article as Markdown: the text people work on, and what agents read. */
const MarkdownPanel: FC<MarkdownPanelProps> = ({
  article,
  title,
  hasDraft,
  editor,
  isReadOnly,
  reviews,
  onAddReview,
}) => {
  const { t } = useTranslation();
  const [tab, setTab] = useState<(typeof TABS)[number]['id']>('source');
  const [source, setSource] = useState('');
  const { data: published = '', error } = useQuery({
    queryKey: ['articleMarkdown', article.id, article.version],
    queryFn: () => getArticleMarkdown(article.id),
    enabled: tab === 'agents',
  });
  const { onCopyToClipBoard } = useClipboard(
    tab === 'source' ? source : published
  );

  const copy = async () => {
    try {
      await onCopyToClipBoard();
      showSuccessToast(t('message.markdown-copied'));
    } catch (failure) {
      showErrorToast(failure as AxiosError);
    }
  };

  return (
    <aside aria-label={t('label.markdown')} className={MARKDOWN_PANEL.panel}>
      <div className={MARKDOWN_PANEL.top}>
        <fieldset
          aria-label={t('label.markdown-view')}
          className={MARKDOWN_PANEL.tabs}>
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
        <button
          className={`${ARTICLE_BUTTON.quietSmall} tw:ml-auto`}
          type="button"
          onClick={copy}>
          <ArticleDuplicate size={16} />
          {t('label.copy')}
        </button>
      </div>
      {tab === 'source' ? (
        <MarkdownSource
          editor={editor}
          frontMatter={getFrontMatter(article, title, hasDraft)}
          isReadOnly={isReadOnly}
          reviews={reviews}
          onAddReview={onAddReview}
          onSourceChange={setSource}
        />
      ) : (
        <>
          <pre className={MARKDOWN_PANEL.source}>{published}</pre>
          <div className={MARKDOWN_PANEL.note}>
            {error
              ? t('server.unexpected-error')
              : t('message.agents-read-approved-version', {
                  version: formatVersion(article.version),
                })}
          </div>
        </>
      )}
    </aside>
  );
};

export default MarkdownPanel;
