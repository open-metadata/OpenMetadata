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
  ArticleAgent,
  ArticleBold,
  ArticleCode,
  ArticleComment,
  ArticleSuggest,
} from '@openmetadata/ui-core-components/icons';
import type { Editor } from '@tiptap/core';
import { FC, RefObject, useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { REVIEW_STYLES } from './ArticlePage.styles';
import { ComposeKind } from './ArticlePage.types';
import { TextRange } from './reviewAnchor.utils';
import { getReplaceable } from './typedChange.utils';
import { useReviewAgent } from './useReviewAgent';

const HEIGHT_ABOVE_WORDS = 50;
const MIN_LEFT = 56;
const WIDTH = 390;

interface SelectionToolbarProps {
  editor: Editor;
  /** The element the toolbar is positioned in. */
  documentRef: RefObject<HTMLElement>;
  canEdit: boolean;
  canComment: boolean;
  canSuggest: boolean;
  onCompose: (kind: ComposeKind, range: TextRange) => void;
}

interface Selected extends TextRange {
  /** The part a suggestion can be about; unset when there is none. */
  replaceable?: TextRange;
  left: number;
  top: number;
}

/** What can be done with the selected words, shown just above them. */
const SelectionToolbar: FC<SelectionToolbarProps> = ({
  editor,
  documentRef,
  canEdit,
  canComment,
  canSuggest,
  onCompose,
}) => {
  const { t } = useTranslation();
  const agent = useReviewAgent();
  // The agent answers with suggestions.
  const canAskAgent = agent && canComment && canSuggest;
  const [selected, setSelected] = useState<Selected>();

  useEffect(() => {
    const update = () => {
      const container = documentRef.current;
      const { from, to, empty } = editor.state.selection;
      const hasWords =
        !empty && editor.state.doc.textBetween(from, to).trim() !== '';
      if (!container || !hasWords) {
        setSelected(undefined);

        return;
      }
      const words = editor.view.coordsAtPos(from);
      const edge = container.getBoundingClientRect();
      setSelected({
        from,
        to,
        replaceable: getReplaceable(editor.state.doc, { from, to }),
        left: Math.max(
          MIN_LEFT,
          Math.min(words.left - edge.left, container.clientWidth - WIDTH)
        ),
        top: Math.max(0, words.top - edge.top - HEIGHT_ABOVE_WORDS),
      });
    };
    editor.on('selectionUpdate', update);

    return () => {
      editor.off('selectionUpdate', update);
    };
  }, [documentRef, editor]);

  if (!selected) {
    return null;
  }

  const { from, to, replaceable } = selected;
  const compose = (kind: ComposeKind, range: TextRange) => {
    onCompose(kind, range);
    setSelected(undefined);
  };

  return (
    <div
      aria-label={t('label.selected-text')}
      className={REVIEW_STYLES.toolbar}
      role="toolbar"
      style={{ left: selected.left, top: selected.top }} // style-guard-allow: above the selected words
      // Pressing a button would otherwise clear the selection it acts on.
      onMouseDown={(event) => event.preventDefault()}>
      {canEdit && (
        <>
          <button
            aria-label={t('label.bold')}
            className={REVIEW_STYLES.toolbarIcon}
            type="button"
            onClick={() => editor.chain().focus().toggleBold().run()}>
            <ArticleBold size={16} />
          </button>
          <button
            aria-label={t('label.code')}
            className={REVIEW_STYLES.toolbarIcon}
            type="button"
            onClick={() => editor.chain().focus().toggleCode().run()}>
            <ArticleCode size={16} />
          </button>
        </>
      )}
      {canComment && (
        <button
          className={REVIEW_STYLES.toolbarButton}
          type="button"
          onClick={() => compose('comment', { from, to })}>
          <ArticleComment size={16} />
          {t('label.comment')}
        </button>
      )}
      {canSuggest && replaceable && (
        <button
          className={REVIEW_STYLES.toolbarButton}
          type="button"
          onClick={() => compose('suggestion', replaceable)}>
          <ArticleSuggest size={16} />
          {t('label.suggest')}
        </button>
      )}
      {canAskAgent && replaceable && (
        <button
          className={REVIEW_STYLES.toolbarButton}
          type="button"
          onClick={() => compose('ask', replaceable)}>
          <ArticleAgent size={16} />
          {t('label.ask-agent')}
        </button>
      )}
    </div>
  );
};

export default SelectionToolbar;
