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
import { ComposeKind } from './ArticlePage.types';
import BlockHandle from './BlockHandle';
import { TextRange } from './reviewAnchor.utils';
import SlashMenu from './SlashMenu';

interface EditingToolsProps {
  editor: Editor;
  documentRef: RefObject<HTMLElement>;
  /** The agent answers with suggestions, so only for someone who may suggest too. */
  canAskAgent: boolean;
  /** Unset for someone who may not comment. */
  onCompose?: (kind: ComposeKind, range: TextRange) => void;
}

/** What someone who edits the text gets around it. */
const EditingTools: FC<EditingToolsProps> = ({
  editor,
  documentRef,
  canAskAgent,
  onCompose,
}) => (
  <>
    <BlockHandle
      canAskAgent={canAskAgent}
      documentRef={documentRef}
      editor={editor}
      onCompose={onCompose}
    />
    <SlashMenu documentRef={documentRef} editor={editor} />
  </>
);

export default EditingTools;
