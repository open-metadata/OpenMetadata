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

import { Extension } from '@tiptap/core';

export interface UndoDecisionOptions {
  /** Takes back the last decision; false when there is none, and the editor undoes typing. */
  onUndo: () => boolean;
}

/** Lets the undo shortcut take back an accepted or rejected change as it does typing. */
export const UndoDecision = Extension.create<UndoDecisionOptions>({
  name: 'undoDecision',
  // Before the editor's own undo.
  priority: 1000,

  addKeyboardShortcuts() {
    return { 'Mod-z': () => this.options.onUndo() };
  },
});
