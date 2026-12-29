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
import { FC, RefObject } from 'react';
import { ArticleMode } from './ArticlePage.types';
import { canType } from './ArticlePage.utils';
import EditingTools from './EditingTools';
import KeepWriting from './KeepWriting';
import SelectionToolbar from './SelectionToolbar';
import { useNewBlock } from './useNewBlock';
import { useReviewComposer } from './useReviewComposer';

interface ArticleToolsProps {
  editor: Editor;
  mode: ArticleMode;
  canComment: boolean;
  canSuggest: boolean;
  documentRef: RefObject<HTMLElement>;
  composer: Pick<ReturnType<typeof useReviewComposer>, 'composing' | 'start'>;
  newBlock: Pick<ReturnType<typeof useNewBlock>, 'review' | 'start'>;
}

/** The menus and buttons that appear around the text in the current mode. */
const ArticleTools: FC<ArticleToolsProps> = ({
  editor,
  mode,
  canComment,
  canSuggest,
  documentRef,
  composer: { composing, start },
  newBlock,
}) => (
  <>
    {canType(mode) && !newBlock.review && (
      <KeepWriting
        editor={editor}
        onNewBlock={mode === 'suggesting' ? newBlock.start : undefined}
      />
    )}
    {mode === 'editing' && (
      <EditingTools
        canAskAgent={canSuggest}
        documentRef={documentRef}
        editor={editor}
        onCompose={canComment ? start : undefined}
      />
    )}
    {mode !== 'viewing' && !composing && (
      <SelectionToolbar
        canComment={canComment}
        canEdit={mode === 'editing'}
        canSuggest={canSuggest}
        documentRef={documentRef}
        editor={editor}
        onCompose={start}
      />
    )}
  </>
);

export default ArticleTools;
