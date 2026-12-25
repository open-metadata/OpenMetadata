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
import { useQueries } from '@tanstack/react-query';
import type { Editor } from '@tiptap/core';
import { AxiosError } from 'axios';
import { FC, useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { ClientErrors } from '../../../../enums/Axios.enum';
import { CATALOG_KIND_LABELS } from '../../../BlockEditor/Extensions/ArticleBlocks/catalogItem.constants';
import { getCatalogItemQuery } from '../../../BlockEditor/Extensions/ArticleBlocks/catalogItem.utils';
import { ARTICLE_BUTTON, ARTICLE_STYLES } from './ArticlePage.styles';
import { CatalogBlock, findCatalogItems } from './catalogBlocks.utils';
import { useEditorDocument } from './useEditorDocument';

/** Tells an editor which blocks show something that was deleted. The text itself stays as it is. */
const MissingItemsNote: FC<{ editor: Editor }> = ({ editor }) => {
  const { t } = useTranslation();
  const doc = useEditorDocument(editor);
  const items = useMemo(() => findCatalogItems(doc), [doc]);
  const missing = useQueries({
    queries: items.map(({ kind, id }) => getCatalogItemQuery(kind, id, t)),
    combine: (results) =>
      results.flatMap(({ data, error }, index) => {
        const item = items[index];
        const isGone =
          (error as AxiosError)?.response?.status === ClientErrors.NOT_FOUND;

        return isGone || data?.isDeleted
          ? [{ ...item, name: data?.name ?? t(CATALOG_KIND_LABELS[item.kind]) }]
          : [];
      }),
  });

  const show = ({ position }: CatalogBlock) => {
    const block = editor.view.nodeDOM(position);
    if (block instanceof HTMLElement) {
      block.scrollIntoView({ block: 'center' });
    }
    editor
      .chain()
      .setNodeSelection(position)
      .focus(undefined, { scrollIntoView: false })
      .run();
  };

  return missing.length > 0 ? (
    <div className={ARTICLE_STYLES.note} data-testid="missing-items-note">
      <output>
        {t('message.blocks-show-deleted-items', { count: missing.length })}
      </output>
      {missing.map((item) => (
        <button
          className={ARTICLE_BUTTON.neutralSmall}
          key={`${item.kind} ${item.id}`}
          type="button"
          onClick={() => show(item)}>
          {item.name}
        </button>
      ))}
    </div>
  ) : null;
};

export default MissingItemsNote;
