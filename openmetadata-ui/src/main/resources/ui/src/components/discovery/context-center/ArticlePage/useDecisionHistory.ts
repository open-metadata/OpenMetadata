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
import type { Transaction } from '@tiptap/pm/state';
import { without } from 'lodash';
import { useEffect, useMemo, useRef } from 'react';

/**
 * The decisions made since the text was last typed in, one entry per press, so that the undo
 * shortcut takes back whatever the person did last: a decision or their typing.
 */
export const useDecisionHistory = (editor: Editor | null) => {
  const entries = useRef<string[][]>([]);

  useEffect(() => {
    const forget = ({ transaction }: { transaction: Transaction }) => {
      if (
        transaction.docChanged &&
        transaction.getMeta('addToHistory') !== false
      ) {
        entries.current = [];
      }
    };
    editor?.on('transaction', forget);

    return () => {
      editor?.off('transaction', forget);
    };
  }, [editor]);

  return useMemo(
    () => ({
      add: (ids: string[]) => entries.current.push(ids),
      /** The last one whose every decision can be taken back; later ones that cannot are dropped. */
      takeLast: (canUndo: (id: string) => boolean = () => true) => {
        let last = entries.current.pop();
        while (last && !last.every(canUndo)) {
          last = entries.current.pop();
        }

        return last;
      },
      /** For decisions that were taken back on their card. */
      remove: (ids: string[]) => {
        entries.current = entries.current
          .map((entry) => without(entry, ...ids))
          .filter(({ length }) => length > 0);
      },
    }),
    []
  );
};
