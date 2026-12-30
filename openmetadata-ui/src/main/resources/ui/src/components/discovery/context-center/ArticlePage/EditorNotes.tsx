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
import { FC } from 'react';
import { DraftSync } from './draftSync.utils';
import MissingItemsNote from './MissingItemsNote';
import RecoveredNote from './RecoveredNote';

interface EditorNotesProps {
  editor: Editor | null;
  sync: DraftSync;
  /** When the text brought back from an earlier visit was typed. */
  recoveredFrom?: number;
}

/** What someone who edits the text should know about it, above the article. */
const EditorNotes: FC<EditorNotesProps> = ({ editor, sync, recoveredFrom }) => (
  <>
    {recoveredFrom && <RecoveredNote sync={sync} typedAt={recoveredFrom} />}
    {editor && <MissingItemsNote editor={editor} />}
  </>
);

export default EditorNotes;
