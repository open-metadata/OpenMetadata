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
import type { EditorView } from '@tiptap/pm/view';
import { EditorContent } from '@tiptap/react';
import { FC, useEffect, useRef } from 'react';
import { useTranslation } from 'react-i18next';
import { EDITOR_OPTIONS } from '../../../../constants/BlockEditor.constants';
import { formatClientContent } from '../../../../utils/BlockEditorPureUtils';
import {
  formatServerContent,
  setEditorContent,
} from '../../../../utils/BlockEditorUtils';
import { useCustomEditor } from '../../../BlockEditor/hooks/useCustomEditor';
import { useEntityAttachment } from '../../../common/EntityDescription/EntityAttachmentProvider/EntityAttachmentProvider';
import { ARTICLE_INPUT_RULES, getArticleExtensions } from './articleExtensions';
import { ARTICLE_BODY } from './ArticlePage.styles';
import { ArticleMode } from './ArticlePage.types';
import { getPastedMarkdown, pasteMarkdown } from './pasteMarkdown.utils';
import { ReviewMarks, ReviewMarksInput, reviewMarksKey } from './reviewMarks';
import { SuggestTyping } from './suggestTyping';
import { UndoDecision } from './undoDecision';

interface ArticleBodyProps {
  /** The text to show. Typing does not change it; `textVersion` says when to show it again. */
  text: string;
  textVersion: number;
  mode: ArticleMode;
  marks: ReviewMarksInput;
  onChange: (text: string) => void;
  onEditorReady: (editor: Editor | null) => void;
  onReviewSelect: (id: string) => void;
  onReviewAccept: (id: string) => void;
  onReviewReject: (id: string) => void;
  /** Takes back the last decision, if that is what the person did last. */
  onUndoDecision: () => boolean;
}

const showMarks = (editor: Editor, marks: ReviewMarksInput) =>
  editor.view.dispatch(editor.state.tr.setMeta(reviewMarksKey, marks));

/**
 * The article's text. It stores what the shared block editor stores, so Classic mode reads the
 * same article, and differs only in how the blocks look and are added.
 */
const ArticleBody: FC<ArticleBodyProps> = ({
  text,
  textVersion,
  mode,
  marks,
  onChange,
  onEditorReady,
  onReviewSelect,
  onReviewAccept,
  onReviewReject,
  onUndoDecision,
}) => {
  const { t } = useTranslation();
  const isEditable = mode !== 'viewing';
  const modeRef = useRef(mode);
  modeRef.current = mode;
  const textRef = useRef(text);
  textRef.current = text;
  const marksRef = useRef(marks);
  marksRef.current = marks;
  // The editor keeps the handlers it was created with, so it calls the latest ones through this.
  const handlersRef = useRef({
    onReviewSelect,
    onReviewAccept,
    onReviewReject,
    onUndoDecision,
  });
  handlersRef.current = {
    onReviewSelect,
    onReviewAccept,
    onReviewReject,
    onUndoDecision,
  };

  const attachment = useEntityAttachment();
  const attachmentRef = useRef(attachment);
  attachmentRef.current = attachment;
  /** Takes a dropped or pasted file, if there is one and uploading is possible here. */
  const addFile = (view: EditorView, data: DataTransfer | null, at: number) => {
    const { allowFileUpload, allowImageUpload, handleFileUpload } =
      attachmentRef.current;
    const file = data?.files[0];
    const canAdd =
      modeRef.current === 'editing' &&
      (allowFileUpload || allowImageUpload) &&
      file !== undefined;
    if (canAdd) {
      handleFileUpload(file, view, at);
    }

    return canAdd;
  };

  const addMarkdown = (view: EditorView, data: DataTransfer | null) => {
    const { parent } = view.state.selection.$from;
    const canAdd = modeRef.current === 'editing' && !parent.type.spec.code;
    const markdown = canAdd ? getPastedMarkdown(data) : undefined;
    if (markdown !== undefined) {
      void pasteMarkdown(view, markdown);
    }

    return markdown !== undefined;
  };

  const editor = useCustomEditor({
    ...EDITOR_OPTIONS,
    enableInputRules: ARTICLE_INPUT_RULES,
    editable: isEditable,
    extensions: [
      ...getArticleExtensions(t),
      SuggestTyping.configure({
        isSuggesting: () => modeRef.current === 'suggesting',
      }),
      UndoDecision.configure({
        onUndo: () => handlersRef.current.onUndoDecision(),
      }),
      ReviewMarks.configure({
        acceptLabel: t('label.accept-change'),
        rejectLabel: t('label.reject-change'),
        onSelect: (id) => handlersRef.current.onReviewSelect(id),
        onAccept: (id) => handlersRef.current.onReviewAccept(id),
        onReject: (id) => handlersRef.current.onReviewReject(id),
      }),
    ],
    onUpdate: ({ editor: updated }) =>
      onChange(formatServerContent(updated.getHTML())),
    editorProps: {
      handlePaste: (view, { clipboardData }) =>
        addFile(view, clipboardData, view.state.selection.from) ||
        addMarkdown(view, clipboardData),
      handleDrop: (view, { clientX, clientY, dataTransfer }) => {
        const place = view.posAtCoords({ left: clientX, top: clientY });

        return addFile(
          view,
          dataTransfer,
          place?.pos ?? view.state.doc.content.size
        );
      },
      attributes: () => ({
        class: ARTICLE_BODY,
        'aria-label': t('label.content'),
        'data-mode': modeRef.current,
      }),
    },
  });

  useEffect(() => {
    // Later than this commit: setting content renders node views, which React does not allow here.
    const timer = setTimeout(() => {
      if (editor && !editor.isDestroyed) {
        setEditorContent(editor, formatClientContent(textRef.current));
        // Loading text starts the editor's state over, which drops the marks.
        showMarks(editor, marksRef.current);
      }
    });

    return () => clearTimeout(timer);
  }, [editor, textVersion]);

  useEffect(() => {
    if (editor && !editor.isDestroyed) {
      // Also when only `mode` changed, so that the text's attributes follow it.
      editor.setEditable(isEditable, false);
    }
  }, [editor, isEditable, mode]);

  useEffect(() => {
    if (editor && !editor.isDestroyed) {
      showMarks(editor, marks);
    }
  }, [editor, marks]);

  useEffect(() => {
    onEditorReady(editor);

    return () => onEditorReady(null);
  }, [editor, onEditorReady]);

  return <EditorContent data-testid="article-body" editor={editor} />;
};

export default ArticleBody;
