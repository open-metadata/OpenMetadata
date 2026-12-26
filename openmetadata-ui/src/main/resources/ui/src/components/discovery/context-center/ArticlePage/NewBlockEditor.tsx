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
import { EditorContent } from '@tiptap/react';
import { FC, useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { EDITOR_OPTIONS } from '../../../../constants/BlockEditor.constants';
import { stripPendingUploadNodes } from '../../../../utils/BlockEditorPureUtils';
import { CatalogPickerContext } from '../../../BlockEditor/Extensions/ArticleBlocks/catalogPicker.context';
import { useCustomEditor } from '../../../BlockEditor/hooks/useCustomEditor';
import { ARTICLE_INPUT_RULES, getArticleExtensions } from './articleExtensions';
import {
  ARTICLE_BODY,
  ARTICLE_BUTTON,
  SUGGESTED_BLOCK,
} from './ArticlePage.styles';
import SlashMenu from './SlashMenu';
import { storeBlocks } from './suggestedBlocks.utils';
import { useAddedContent } from './useAddedContent';

interface NewBlockEditorProps {
  /** While it is on its way to the server nothing about it can change. */
  isSending: boolean;
  /** Gives what was typed since the block was asked for, which it goes on from. */
  takeEarly: () => string;
  onCancel: () => void;
  onChange: (written: string) => void;
  onSubmit: () => Promise<boolean>;
}

/** Whoever writes a block chooses what it shows. */
const PICKING = { canPick: true, linkedIds: [] };

/** What a key does to the whole block: Mod-Enter suggests it; Escape, or Backspace in an empty one, closes it. */
const getKeyAction = (
  { key, metaKey, ctrlKey }: KeyboardEvent,
  isBlank: boolean
): 'submit' | 'cancel' | undefined => {
  let action: 'submit' | 'cancel' | undefined;
  if (key === 'Enter' && (metaKey || ctrlKey)) {
    action = 'submit';
  } else if (key === 'Escape' || (key === 'Backspace' && isBlank)) {
    action = 'cancel';
  }

  return action;
};

/** Writes new blocks as one suggestion, with everything a block of the article can be. */
const NewBlockEditor: FC<NewBlockEditorProps> = ({
  isSending,
  takeEarly,
  onCancel,
  onChange,
  onSubmit,
}) => {
  const { t } = useTranslation();
  const frameRef = useRef<HTMLFieldSetElement>(null);
  const [isEmpty, setIsEmpty] = useState(true);
  /** Nothing at all, not even a block that has no words yet. */
  const [isBlank, setIsBlank] = useState(true);
  const changeRef = useRef(onChange);
  changeRef.current = onChange;
  const editorRef = useRef<Editor | null>(null);
  const added = useAddedContent(() => true, editorRef);

  const canSubmit = !isEmpty && !isSending;
  const handleKey = (event: KeyboardEvent): boolean => {
    const action = getKeyAction(event, isBlank);
    if (action === 'cancel' && !isSending) {
      onCancel();
    } else if (action === 'submit' && canSubmit) {
      void onSubmit();
    }

    return Boolean(action);
  };
  const handleKeyRef = useRef(handleKey);
  handleKeyRef.current = handleKey;

  const editor = useCustomEditor({
    ...EDITOR_OPTIONS,
    content: '',
    editable: true,
    enableInputRules: ARTICLE_INPUT_RULES,
    extensions: getArticleExtensions(t),
    onFocus: ({ editor: { view } }) => {
      const early = takeEarly();
      if (early) {
        view.dispatch(view.state.tr.insertText(early));
      }
    },
    onUpdate: ({ editor: { state } }) => {
      const written = stripPendingUploadNodes(storeBlocks(state.doc));
      setIsEmpty(!written);
      setIsBlank(!written && state.doc.childCount === 1);
      changeRef.current(written);
    },
    editorProps: {
      ...added,
      handleKeyDown: (_view, event) => handleKeyRef.current(event),
      attributes: {
        class: ARTICLE_BODY,
        'aria-label': t('label.new-block'),
        'data-mode': 'editing',
      },
    },
  });

  editorRef.current = editor;

  useEffect(() => {
    editor?.commands.focus('end');
  }, [editor]);

  useEffect(() => {
    editor?.setEditable(!isSending, false);
    // It was refused, and the cursor went when the block was closed for typing.
    if (editor && !isSending && document.activeElement === document.body) {
      editor.commands.focus();
    }
  }, [editor, isSending]);

  return (
    <fieldset
      aria-label={t('label.new-block')}
      className={SUGGESTED_BLOCK.new}
      data-testid="new-block"
      ref={frameRef}>
      <CatalogPickerContext.Provider value={PICKING}>
        <EditorContent editor={editor} />
      </CatalogPickerContext.Provider>
      {editor && <SlashMenu documentRef={frameRef} editor={editor} />}
      <div className={SUGGESTED_BLOCK.actions}>
        <button
          className={ARTICLE_BUTTON.mainSmall}
          disabled={!canSubmit}
          type="button"
          onClick={onSubmit}>
          {t('label.suggest')}
        </button>
        <button
          className={ARTICLE_BUTTON.neutralSmall}
          disabled={isSending}
          type="button"
          onClick={onCancel}>
          {t('label.cancel')}
        </button>
      </div>
    </fieldset>
  );
};

export default NewBlockEditor;
