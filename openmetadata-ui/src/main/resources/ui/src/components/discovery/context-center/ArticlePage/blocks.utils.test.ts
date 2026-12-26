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

import { Editor } from '@tiptap/core';
import { TFunction } from 'i18next';
import { getArticleExtensions } from './articleExtensions';
import {
  addBlockBelow,
  BlockType,
  deleteBlock,
  duplicateBlock,
  getBlock,
  getBlockFrom,
  getBlockType,
  getBlockWords,
  getSlashCommand,
  insertBlock,
  moveBlock,
  turnInto,
} from './blocks.utils';

const createEditor = (content: string) =>
  new Editor({
    content,
    extensions: getArticleExtensions(((key: string) => key) as TFunction),
  });

/** What is stored, without the classes and sizes the shared editor adds. */
const stored = (editor: Editor) =>
  editor
    .getHTML()
    .replaceAll(/ (class|style|data-om-[a-z-]+|colspan|rowspan)="[^"]*"/g, '');

const find = (editor: Editor, words: string) => {
  let position = -1;
  editor.state.doc.descendants((node, offset) => {
    if (node.isText && node.text?.includes(words)) {
      position = offset;
    }
  });
  const block = getBlock(editor.state.doc, position);
  if (!block) {
    throw new Error(`No block says "${words}"`);
  }

  return { block, position };
};

const TWO = '<p>One</p><p>Two</p>';
const LIST = '<ul><li><p>One</p></li><li><p>Two</p></li></ul>';

describe('blocks of an article', () => {
  it('has no block at a place the text no longer reaches', () => {
    const { doc } = createEditor('<p>One</p>').state;

    expect(getBlock(doc, doc.content.size + 1)).toBeUndefined();
  });

  it.each([
    ['a divider', '<hr>'],
    [
      'a picture',
      '<div data-type="file-attachment" data-url="https://x.y/a.png" data-is-image="true"></div>',
    ],
    [
      'a live item',
      '<div data-type="catalog-item" data-kind="metric" data-id="m-1"></div>',
    ],
  ])('deletes %s and not the block after it', (_, html) => {
    const editor = createEditor(`<p>One</p>${html}<p>Two</p>`);
    const block = getBlockFrom(editor.state.doc, 5);

    expect(block?.node.isLeaf).toBe(true);

    block && deleteBlock(editor, block);

    expect(stored(editor)).toBe(TWO);
  });

  it('finds a block of text, a list item and nothing by where they start', () => {
    const { doc } = createEditor(`<p>One</p>${LIST}`).state;

    expect(getBlockFrom(doc, 0)).toMatchObject({ from: 0, to: 5 });
    expect(getBlockFrom(doc, 6)?.node.type.name).toBe('listItem');
    expect(getBlockFrom(doc, doc.content.size)).toBeUndefined();
  });

  it.each<[BlockType, string]>([
    ['text', '<p>Words</p>'],
    ['heading', '<h2>Words</h2>'],
    ['smallHeading', '<h3>Words</h3>'],
    ['bullets', '<ul><li><p>Words</p></li></ul>'],
    ['numbers', '<ol><li><p>Words</p></li></ol>'],
    ['quote', '<blockquote><p>Words</p></blockquote>'],
    ['rule', '<div data-level="must" data-type="rule">Words</div>'],
    ['agents', '<div data-type="agents">Words</div>'],
    ['toggle', '<div data-type="toggle"><p>Words</p><p></p></div>'],
    ['code', '<pre><code>Words</code></pre>'],
  ])('turns text into %s and keeps the words', (type, expected) => {
    const editor = createEditor('<p>Words</p>');
    turnInto(editor, 1, type);

    expect(stored(editor)).toBe(expected);
  });

  it('turns text into a to-do and a callout that the shared editor reads', () => {
    const todo = createEditor('<p>Words</p>');
    turnInto(todo, 1, 'todo');
    const callout = createEditor('<p>Words</p>');
    turnInto(callout, 1, 'callout');

    expect(todo.getJSON().content?.[0]).toMatchObject({
      type: 'taskList',
      content: [{ type: 'taskItem', attrs: { checked: false } }],
    });
    expect(callout.getJSON().content?.[0]).toMatchObject({
      type: 'callout',
      attrs: { calloutType: 'note' },
    });
  });

  it('turns a rule back into text', () => {
    const editor = createEditor('<div data-type="rule">Words</div>');
    turnInto(editor, 1, 'text');

    expect(stored(editor)).toBe('<p>Words</p>');
  });

  it('puts a block in place of the slash command', () => {
    const editor = createEditor('<p>/div</p>');
    editor.commands.setTextSelection(5);
    const command = getSlashCommand(editor);

    expect(command).toEqual({ query: 'div', from: 1, to: 5 });

    insertBlock(editor.chain(), { from: 1, to: 5 }, 'divider');

    expect(stored(editor)).toBe('<hr><p></p>');
  });

  it.each<BlockType>(['table', 'metric', 'term', 'lineage', 'quality'])(
    'adds a %s block that waits for an item to be picked',
    (kind) => {
      const editor = createEditor('<p>/</p>');
      insertBlock(editor.chain(), { from: 1, to: 2 }, kind);

      expect(stored(editor)).toContain(
        `<div data-kind="${kind}" data-type="catalog-item"></div>`
      );
    }
  );

  it('starts a verified query with an empty question', () => {
    const editor = createEditor('<p>/</p>');
    insertBlock(editor.chain(), { from: 1, to: 2 }, 'query');

    expect(stored(editor)).toBe(
      '<div data-question="" data-type="query"><pre>SELECT </pre></div>'
    );
  });

  it('does not take a slash inside a sentence for a command', () => {
    const editor = createEditor('<p>Yes/no</p>');
    editor.commands.setTextSelection(5);

    expect(getSlashCommand(editor)).toBeUndefined();
  });

  it('duplicates a block below itself', () => {
    const editor = createEditor(TWO);
    duplicateBlock(editor, find(editor, 'One').block);

    expect(stored(editor)).toBe('<p>One</p><p>One</p><p>Two</p>');
  });

  it.each([
    ['blocks', TWO, '<p>Two</p><p>One</p>'],
    [
      'items of a list',
      LIST,
      '<ul><li><p>Two</p></li><li><p>One</p></li></ul>',
    ],
  ])('moves %s up and down, and says where they went', (_, before, after) => {
    const editor = createEditor(before);
    const start = moveBlock(editor, find(editor, 'Two').block, -1);

    expect(stored(editor)).toBe(after);
    expect(find(editor, 'Two').block.from).toBe(start);

    const end = moveBlock(editor, find(editor, 'Two').block, 1);

    expect(stored(editor)).toBe(before);
    expect(find(editor, 'Two').block.from).toBe(end);
  });

  it('leaves the first block where it is when moved up', () => {
    const editor = createEditor(TWO);
    moveBlock(editor, find(editor, 'One').block, -1);

    expect(stored(editor)).toBe(TWO);
  });

  it('leaves an empty line when the only block is deleted', () => {
    const editor = createEditor('<h2>One</h2>');
    deleteBlock(editor, find(editor, 'One').block);

    expect(editor.getText()).toBe('');
    expect(editor.state.doc.childCount).toBe(1);
  });

  it('deletes a list with its last item', () => {
    const editor = createEditor('<ul><li><p>One</p></li></ul><p>Two</p>');
    deleteBlock(editor, find(editor, 'One').block);

    expect(stored(editor)).toBe('<p>Two</p>');
  });

  it('starts a block below a whole list, not inside it', () => {
    const editor = createEditor(LIST);
    addBlockBelow(editor, find(editor, 'One').block);

    expect(stored(editor)).toBe(`${LIST}<p>/</p>`);
    expect(getSlashCommand(editor)?.query).toBe('');
  });

  it('finds the words and kind of a block', () => {
    const editor = createEditor(
      '<p>One</p><ol><li><p>Two <strong>bold</strong></p></li></ol>'
    );
    const { block } = find(editor, 'Two');
    const words = getBlockWords(block);

    expect(words && editor.state.doc.textBetween(words.from, words.to)).toBe(
      'Two bold'
    );
    expect(getBlockType(editor.state.doc, block)).toBeUndefined();
    expect(getBlockType(editor.state.doc, find(editor, 'One').block)).toBe(
      'text'
    );
  });
});
