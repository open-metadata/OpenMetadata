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
  ArticleClose,
} from '@openmetadata/ui-core-components/icons';
import { EditorContent } from '@tiptap/react';
import { FC } from 'react';
import { useTranslation } from 'react-i18next';
import { EDITOR_OPTIONS } from '../../../../constants/BlockEditor.constants';
import { InlineReview } from '../../../../generated/entity/feed/inlineReview';
import { formatClientContent } from '../../../../utils/BlockEditorPureUtils';
import { toEditorHtml } from '../../../../utils/BlockEditorUtils';
import { useCustomEditor } from '../../../BlockEditor/hooks/useCustomEditor';
import { getArticleExtensions } from './articleExtensions';
import {
  ARTICLE_BODY,
  ARTICLE_MARK,
  SUGGESTED_BLOCK,
} from './ArticlePage.styles';
import { isUnsent } from './unsentSuggestions.utils';

interface SuggestedBlockProps {
  review: InlineReview;
  isSelected: boolean;
  /** Whether it can be accepted and rejected; one that was never sent can always be dropped. */
  canDecide: boolean;
  onAccept: (id: string) => void;
  onReject: (id: string) => void;
  onSelect: (id: string) => void;
}

/** Blocks someone suggested, as they would look in the article. */
const SuggestedBlock: FC<SuggestedBlockProps> = ({
  review: { id, replacement = '' },
  isSelected,
  canDecide,
  onAccept,
  onReject,
  onSelect,
}) => {
  const { t } = useTranslation();
  const editor = useCustomEditor({
    ...EDITOR_OPTIONS,
    content: toEditorHtml(formatClientContent(replacement)),
    editable: false,
    extensions: getArticleExtensions(t),
    editorProps: {
      attributes: { class: ARTICLE_BODY, 'data-mode': 'viewing' },
    },
  });

  return (
    <fieldset
      aria-label={t('label.new-block')}
      className={
        isSelected
          ? SUGGESTED_BLOCK.suggestedSelected
          : SUGGESTED_BLOCK.suggested
      }>
      {/* A shortcut for the pointer; the card in the margin is the button for it. */}
      {/* eslint-disable-next-line jsx-a11y/click-events-have-key-events, jsx-a11y/no-static-element-interactions */}
      <div className="tw:min-w-0 tw:flex-1" onClick={() => onSelect(id)}>
        <EditorContent editor={editor} />
      </div>
      {(canDecide || isUnsent(id)) && (
        <span className={ARTICLE_MARK.decide}>
          {canDecide && (
            <button
              aria-label={t('label.accept-change')}
              className={ARTICLE_MARK.accept}
              type="button"
              onClick={() => onAccept(id)}>
              <ArticleCheck size={15} />
            </button>
          )}
          <button
            aria-label={t('label.reject-change')}
            className={ARTICLE_MARK.reject}
            type="button"
            onClick={() => onReject(id)}>
            <ArticleClose size={15} />
          </button>
        </span>
      )}
    </fieldset>
  );
};

export default SuggestedBlock;
