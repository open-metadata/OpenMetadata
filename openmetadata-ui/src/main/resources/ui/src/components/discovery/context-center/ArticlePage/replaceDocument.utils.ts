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
import { Node } from '@tiptap/pm/model';
import { allowTextChange } from './suggestTyping';

/**
 * Makes the editor's text the given one by changing only the part that differs, so that comments
 * elsewhere keep their place and undo takes back one edit.
 */
export const replaceDocument = (editor: Editor, next: Node) => {
  const { doc, tr } = editor.state;
  const start = doc.content.findDiffStart(next.content);
  const end = doc.content.findDiffEnd(next.content);
  if (start === null || !end) {
    return;
  }
  // Repeated characters can make the two searches pass each other.
  const overlap = Math.max(0, start - Math.min(end.a, end.b));
  editor.view.dispatch(
    allowTextChange(tr).replace(
      start,
      end.a + overlap,
      next.slice(start, end.b + overlap)
    )
  );
};
