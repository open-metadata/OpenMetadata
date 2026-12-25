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
import { FC, useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { ARTICLE_END } from './ArticlePage.styles';

const endsEmpty = ({ state }: Editor) => {
  const last = state.doc.lastChild;

  return last?.type.name === 'paragraph' && last.childCount === 0;
};

interface KeepWritingProps {
  editor: Editor;
  isSuggesting: boolean;
}

/** The space under the last block; pressing it starts a new one, or goes on after the last words. */
const KeepWriting: FC<KeepWritingProps> = ({ editor, isSuggesting }) => {
  const { t } = useTranslation();
  const [isHidden, setIsHidden] = useState(() => endsEmpty(editor));

  useEffect(() => {
    const update = () => setIsHidden(endsEmpty(editor));
    update();
    editor.on('transaction', update);

    return () => {
      editor.off('transaction', update);
    };
  }, [editor]);

  const handlePress = () => {
    const chain = editor.chain();
    if (!isSuggesting) {
      chain.insertContentAt(editor.state.doc.content.size, {
        type: 'paragraph',
      });
    }
    chain.focus('end').run();
  };

  if (isHidden) {
    return null;
  }

  return (
    <button className={ARTICLE_END.hint} type="button" onClick={handlePress}>
      {t('message.keep-writing-or-type-slash')}
    </button>
  );
};

export default KeepWriting;
