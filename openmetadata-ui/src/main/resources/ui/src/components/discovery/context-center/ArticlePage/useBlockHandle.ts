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
import { RefObject, useCallback, useEffect, useState } from 'react';
import { getBlock } from './blocks.utils';

interface HandlePlace {
  /** Where the block starts in the document. */
  from: number;
  /** Where the block starts on screen, inside the element the handle is positioned in. */
  top: number;
}

const LIST_ITEM = 'li';

/** The element of the block under the pointer: a list item, or else a whole block. */
const findBlockElement = (root: HTMLElement, target: EventTarget | null) => {
  let element = target instanceof Element ? target : null;
  if (!element || element === root || !root.contains(element)) {
    return null;
  }
  const item = element.closest(LIST_ITEM);
  if (item && root.contains(item)) {
    return item;
  }
  while (element && element.parentElement !== root) {
    element = element.parentElement;
  }

  return element;
};

/** Keeps the handle beside the block under the pointer, or else the one with the cursor. */
export const useBlockHandle = (
  editor: Editor,
  documentRef: RefObject<HTMLElement>
) => {
  const [place, setPlace] = useState<HandlePlace>();
  const [isPointed, setIsPointed] = useState(false);

  const moveTo = useCallback(
    (from: number) => {
      const element = editor.view.nodeDOM(from);
      const container = documentRef.current;
      if (element instanceof HTMLElement && container) {
        const margin = Number.parseFloat(getComputedStyle(element).marginTop);
        const top =
          element.getBoundingClientRect().top -
          container.getBoundingClientRect().top -
          margin;
        setPlace((previous) =>
          previous?.from === from && previous.top === top
            ? previous
            : { from, top }
        );
      } else {
        setPlace(undefined);
      }
    },
    [documentRef, editor]
  );

  useEffect(() => {
    const root = editor.view.dom;
    const point = ({ target }: PointerEvent) => {
      const element = findBlockElement(root, target);
      const block = element
        ? getBlock(editor.state.doc, editor.view.posAtDOM(element, 0))
        : undefined;
      if (block) {
        moveTo(block.from);
      }
      setIsPointed(block !== undefined);
    };
    const leave = () => setIsPointed(false);
    const follow = () => {
      const block = getBlock(editor.state.doc, editor.state.selection.from);
      if (block) {
        moveTo(block.from);
      }
    };
    const keep = ({ transaction }: { transaction: Transaction }) =>
      setPlace((previous) =>
        previous && transaction.docChanged
          ? { ...previous, from: transaction.mapping.map(previous.from) }
          : previous
      );
    root.addEventListener('pointermove', point);
    root.addEventListener('pointerleave', leave);
    editor.on('transaction', keep);
    editor.on('selectionUpdate', follow);

    return () => {
      root.removeEventListener('pointermove', point);
      root.removeEventListener('pointerleave', leave);
      editor.off('transaction', keep);
      editor.off('selectionUpdate', follow);
    };
  }, [editor, moveTo]);

  return { place, isPointed, moveTo };
};
