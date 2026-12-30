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

import type { Extensions } from '@tiptap/core';
import { TFunction } from 'i18next';
import { EDITOR_OPTIONS } from '../../../../constants/BlockEditor.constants';
import blockEditorExtensionsClassBase from '../../../../utils/BlockEditorExtensionsClassBase';
import { BlockTyping } from './blockTyping';
import { getArticleBlocks } from './blockViews';

/** What the page does its own way: the block menu, the handle, the prompts and the last block. */
const REPLACED = new Set([
  'dragAndDrop',
  'placeholder',
  'slashCommand',
  'trailingNode',
]);

/** The shared editor's extensions, so both store the same, with this page's own look and menus. */
export const getArticleExtensions = (t: TFunction): Extensions => {
  const blocks = getArticleBlocks(t);
  const names = new Set([...REPLACED, ...blocks.map(({ name }) => name)]);
  // The starter kit brings its own code block.
  const shared = blockEditorExtensionsClassBase
    .getExtensions()
    .filter(({ name }) => !names.has(name))
    .map((extension) =>
      extension.name === 'starterKit'
        ? extension.configure({ ...extension.options, codeBlock: false })
        : extension
    );

  return [...shared, ...blocks, BlockTyping.configure({ t })];
};

const { enableInputRules } = EDITOR_OPTIONS;

/** Which extensions may turn typed Markdown into blocks: the shared editor's, and this page's. */
export const ARTICLE_INPUT_RULES = [
  ...(Array.isArray(enableInputRules) ? enableInputRules : []),
  'heading',
  BlockTyping.name,
];
