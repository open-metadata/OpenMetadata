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
import type { Node as DocumentNode } from '@tiptap/pm/model';
import { FileType } from '../../../BlockEditor/BlockEditor.interface';
import { CatalogKind } from '../../../BlockEditor/Extensions/ArticleBlocks/catalogItem.types';
import { TextRange } from './reviewAnchor.utils';

export type BlockType =
  | 'agents'
  | CatalogKind
  | 'bullets'
  | 'callout'
  | 'code'
  | 'divider'
  | 'heading'
  | 'image'
  | 'numbers'
  | 'query'
  | 'quote'
  | 'rule'
  | 'smallHeading'
  | 'grid'
  | 'text'
  | 'todo'
  | 'toggle';

export interface Block extends TextRange {
  node: DocumentNode;
}

export type Chain = ReturnType<Editor['chain']>;

const LIST_ITEMS = new Set(['listItem', 'taskItem']);
/** A slash and this much text still counts as a search for a block. */
const MAX_SLASH_LENGTH = 24;

const insertItem = (kind: CatalogKind) => (chain: Chain) =>
  chain
    .command(({ editor }) => {
      editor.storage.catalogItem.isAdding = true;

      return true;
    })
    .insertContent({ type: 'catalogItem', attrs: { kind } });

/** What makes the paragraph with the cursor into each kind of block. */
const MAKE: Record<BlockType, (chain: Chain) => Chain> = {
  table: insertItem('table'),
  metric: insertItem('metric'),
  term: insertItem('term'),
  lineage: insertItem('lineage'),
  quality: insertItem('quality'),
  query: (chain) => chain.setNode('verifiedQuery').insertContent('SELECT '),
  text: (chain) => chain,
  heading: (chain) => chain.setNode('heading', { level: 2 }),
  smallHeading: (chain) => chain.setNode('heading', { level: 3 }),
  bullets: (chain) => chain.toggleBulletList(),
  numbers: (chain) => chain.toggleOrderedList(),
  todo: (chain) => chain.toggleTaskList(),
  quote: (chain) => chain.wrapIn('blockquote'),
  divider: (chain) => chain.setHorizontalRule(),
  rule: (chain) => chain.setNode('articleRule'),
  agents: (chain) => chain.setNode('agentNote'),
  callout: (chain) => chain.wrapIn('callout', { calloutType: 'note' }),
  toggle: (chain) =>
    chain.wrapIn('articleToggle').command(({ tr }) => {
      const { $from } = tr.selection;
      const title = $from.parent;
      // Room for the part that stays folded, under a title that is already there.
      tr.insert($from.after(), title.type.create());

      return true;
    }),
  code: (chain) => chain.setNode('codeBlock', { language: 'sql' }),
  grid: (chain) => chain.insertTable({ rows: 3, cols: 3, withHeaderRow: true }),
  image: (chain) =>
    chain.setFile({
      url: '',
      fileName: '',
      fileSize: null,
      mimeType: FileType.IMAGE,
      type: FileType.IMAGE,
      isImage: true,
    }),
};

/**
 * The block at a position: one item of a list, or else a whole block of the article. There is none
 * when the text was replaced by a shorter one since the position was taken.
 */
export const getBlock = (
  doc: DocumentNode,
  position: number
): Block | undefined => {
  if (position > doc.content.size) {
    return undefined;
  }
  const place = doc.resolve(position);
  const depths = Array.from(
    { length: place.depth },
    (_, index) => place.depth - index
  );
  const depth =
    depths.find((level) => LIST_ITEMS.has(place.node(level).type.name)) ??
    Math.min(1, place.depth);
  const node = depth > 0 ? place.node(depth) : place.nodeAfter;
  const from = depth > 0 ? place.before(depth) : position;

  return node ? { node, from, to: from + node.nodeSize } : undefined;
};

/** The block that starts at a position. A picture, divider or live item has no place inside it. */
export const getBlockFrom = (
  doc: DocumentNode,
  from: number
): Block | undefined => {
  const node = from < doc.content.size ? doc.nodeAt(from) : null;

  return node?.isBlock && node.isLeaf
    ? { node, from, to: from + node.nodeSize }
    : getBlock(doc, from + 1);
};

/** Changes the kind of the block with the cursor and keeps its words. */
export const turnInto = (editor: Editor, position: number, type: BlockType) =>
  MAKE[type](
    editor.chain().focus().setTextSelection(position).clearNodes()
  ).run();

/** Puts a new block in place of what was typed to ask for it. */
export const insertBlock = (chain: Chain, typed: TextRange, type: BlockType) =>
  MAKE[type](chain.deleteRange(typed)).run();

export const duplicateBlock = (editor: Editor, { node, to }: Block) =>
  editor.view.dispatch(editor.state.tr.insert(to, node.copy(node.content)));

/** Swaps a block with the one beside it, and says where it starts now. */
export const moveBlock = (
  editor: Editor,
  { node, from, to }: Block,
  by: -1 | 1
): number => {
  const place = editor.state.doc.resolve(from);
  const index = place.index() + by;
  const neighbour = index < 0 ? null : place.parent.maybeChild(index);
  const target = from + by * (neighbour?.nodeSize ?? 0);
  if (neighbour) {
    editor.view.dispatch(editor.state.tr.delete(from, to).insert(target, node));
  }

  return target;
};

export const deleteBlock = (editor: Editor, { from, to }: Block) => {
  const place = editor.state.doc.resolve(from);
  // The last item takes its list with it.
  const isWholeList = place.depth > 0 && place.parent.childCount === 1;
  editor.view.dispatch(
    isWholeList
      ? editor.state.tr.delete(place.before(), place.after())
      : editor.state.tr.delete(from, to)
  );
};

/** Starts a new block under another one, with the block menu open. */
export const addBlockBelow = (editor: Editor, { to }: Block) => {
  const top = editor.state.doc.resolve(to);
  const place = top.depth > 0 ? top.after(1) : to;
  editor
    .chain()
    .insertContentAt(place, {
      type: 'paragraph',
      content: [{ type: 'text', text: '/' }],
    })
    .focus(place + 2)
    .run();
};

/** What the person searches the block menu for, and where they typed it. */
export const getSlashCommand = ({
  state,
}: Editor): (TextRange & { query: string }) | undefined => {
  const { empty, $from } = state.selection;
  const text = $from.parent.textContent;
  const isCommand =
    empty &&
    $from.parent.type.name === 'paragraph' &&
    text.startsWith('/') &&
    text.length < MAX_SLASH_LENGTH;

  return isCommand
    ? {
        query: text.slice(1).trim().toLowerCase(),
        from: $from.start(),
        to: $from.end(),
      }
    : undefined;
};

const EMBEDDED = new Set([
  'catalogItem',
  'fileAttachment',
  'horizontalRule',
  'table',
]);

/** Whether a block is written as text, so it can become another kind or be commented on. */
export const isTextBlock = ({ node }: Block) => !EMBEDDED.has(node.type.name);

const TYPE_OF_NODE: Partial<Record<string, BlockType>> = {
  agentNote: 'agents',
  articleRule: 'rule',
  callout: 'callout',
  heading: 'heading',
  listItem: 'bullets',
  paragraph: 'text',
};

/** Which of the kinds in the block's own menu it already is. */
export const getBlockType = (
  doc: DocumentNode,
  { node, from }: Block
): BlockType | undefined =>
  doc.resolve(from).parent.type.name === 'orderedList'
    ? undefined
    : TYPE_OF_NODE[node.type.name];

/** The words of a block, without its edges. */
export const getBlockWords = ({ node, from }: Block): TextRange | undefined => {
  let start: number | undefined;
  let end = 0;
  node.descendants((child, offset) => {
    if (child.isText) {
      const position = from + 1 + offset;
      start ??= position;
      end = position + child.nodeSize;
    }
  });

  return start === undefined ? undefined : { from: start, to: end };
};
