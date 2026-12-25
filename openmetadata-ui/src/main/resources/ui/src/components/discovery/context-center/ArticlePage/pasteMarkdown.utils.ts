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
import { Slice } from '@tiptap/pm/model';
import type { EditorView } from '@tiptap/pm/view';
import { readNamedMarkdown } from './readNamedMarkdown.utils';

/** What VS Code adds when it copies plain text, together with the HTML that colours it. */
const CODE_EDITOR_TYPE = 'vscode-editor-data';
const MARKDOWN = /\n|^(?:#{1,6} |[-*+] |\d+\. |> |:::|::\w+\{|```)|\*\*|`|\]\(/;

/** The Markdown in what is pasted. Text copied from a page brings its own formatting instead. */
export const getPastedMarkdown = (data: DataTransfer | null) => {
  const text = data?.getData('text/plain') ?? '';
  const hasFormatting =
    data?.types.includes('text/html') && !data.types.includes(CODE_EDITOR_TYPE);

  return !hasFormatting && MARKDOWN.test(text) ? text : undefined;
};

/** Puts Markdown in the text as blocks. What names nothing in the catalog stays as text. */
export const pasteMarkdown = async (view: EditorView, source: string) => {
  const { content } = await readNamedMarkdown(view.state.schema, source);

  if (!view.isDestroyed) {
    view.dispatch(
      view.state.tr
        .replaceSelection(Slice.maxOpen(content))
        .setMeta('uiEvent', 'paste')
        .scrollIntoView()
    );
  }
};
