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
import { closeHistory } from '@tiptap/pm/history';
import type { EditorState } from '@tiptap/pm/state';
import type { EditorView } from '@tiptap/pm/view';
import type { Editor } from '@tiptap/core';
import { RefObject, useMemo, useRef } from 'react';
import { useEntityAttachment } from '../../../common/EntityDescription/EntityAttachmentProvider/EntityAttachmentProvider';
import { getPastedMarkdown, pasteMarkdown } from './pasteMarkdown.utils';
import { fillCells } from './tableChanges.utils';

const FILE_BLOCK = 'fileAttachment';

/** Whether an image block that has no image yet stands here, waiting for one. */
const isEmptyImage = ({ doc }: EditorState, position: number): boolean => {
  const node = position < 0 ? null : doc.nodeAt(position);
  const { isImage, isUploading, url } = node?.attrs ?? {};

  return (
    node?.type.name === FILE_BLOCK && Boolean(isImage) && !isUploading && !url
  );
};

/**
 * Office programs add a picture of what was copied, which nobody wants in place of the words. A
 * file copied from a folder comes with its name, which is not what was copied.
 */
const hasWords = (data: DataTransfer | null): boolean => {
  const words = data?.getData('text/plain').trim();

  return Boolean(words) && words !== data?.files[0]?.name;
};

/** Takes files that are dropped or pasted, and turns pasted Markdown into blocks. */
export const useAddedContent = (
  isAllowed: () => boolean,
  editorRef: RefObject<Editor | null>
) => {
  const isAllowedRef = useRef(isAllowed);
  isAllowedRef.current = isAllowed;
  const attachment = useEntityAttachment();
  const attachmentRef = useRef(attachment);
  attachmentRef.current = attachment;

  // The editor keeps the handlers it was created with, so they read the latest values themselves.
  return useMemo(() => {
    const addFile = (
      view: EditorView,
      data: DataTransfer | null,
      at: number
    ) => {
      const { allowFileUpload, allowImageUpload, handleFileUpload } =
        attachmentRef.current;
      const file = data?.files[0];
      const canAdd =
        isAllowedRef.current() &&
        (allowFileUpload || allowImageUpload) &&
        file !== undefined;
      if (canAdd) {
        if (isEmptyImage(view.state, at)) {
          view.dispatch(view.state.tr.delete(at, at + 1));
        }
        void handleFileUpload(file, view, at);
      }

      return canAdd;
    };

    const addMarkdown = (view: EditorView, data: DataTransfer | null) => {
      const { parent } = view.state.selection.$from;
      const canAdd = isAllowedRef.current() && !parent.type.spec.code;
      const markdown = canAdd ? getPastedMarkdown(data) : undefined;
      if (markdown !== undefined && editorRef.current) {
        void pasteMarkdown(editorRef.current, markdown);
      }

      return markdown !== undefined;
    };

    const addCells = (view: EditorView, data: DataTransfer | null) => {
      const filled = isAllowedRef.current()
        ? fillCells(view.state, data?.getData('text/plain') ?? '')
        : undefined;
      if (filled) {
        view.dispatch(closeHistory(filled).setMeta('uiEvent', 'paste'));
      }

      return filled !== undefined;
    };

    return {
      handlePaste: (view: EditorView, { clipboardData }: ClipboardEvent) =>
        addCells(view, clipboardData) ||
        (!hasWords(clipboardData) &&
          addFile(view, clipboardData, view.state.selection.from)) ||
        addMarkdown(view, clipboardData),
      handleDrop: (
        view: EditorView,
        { clientX, clientY, dataTransfer }: DragEvent
      ) => {
        const { pos = view.state.doc.content.size, inside = -1 } =
          view.posAtCoords({ left: clientX, top: clientY }) ?? {};
        const at = isEmptyImage(view.state, inside) ? inside : pos;

        return addFile(view, dataTransfer, at);
      },
    };
  }, [editorRef]);
};
