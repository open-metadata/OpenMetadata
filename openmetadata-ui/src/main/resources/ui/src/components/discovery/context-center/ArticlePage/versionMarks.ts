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
import { Plugin } from '@tiptap/pm/state';
import { Decoration, DecorationSet } from '@tiptap/pm/view';
import { VERSION_MARK } from './ArticlePage.styles';
import { DocumentChange } from './documentDiff.utils';

const toDecoration = ({ kind, from, to, isBlock }: DocumentChange) =>
  isBlock
    ? Decoration.node(from, to, { class: VERSION_MARK.block[kind] })
    : Decoration.inline(from, to, {
        class: VERSION_MARK.words[kind],
        nodeName: kind === 'removed' ? 'del' : 'ins',
      });

/** Shows what a version changed inside its text. */
export const VersionMarks = Extension.create<{ changes: DocumentChange[] }>({
  name: 'versionMarks',

  addOptions() {
    return { changes: [] };
  },

  addProseMirrorPlugins() {
    const { changes } = this.options;

    return [
      new Plugin({
        props: {
          decorations: ({ doc }) =>
            DecorationSet.create(doc, changes.map(toDecoration)),
        },
      }),
    ];
  },
});
