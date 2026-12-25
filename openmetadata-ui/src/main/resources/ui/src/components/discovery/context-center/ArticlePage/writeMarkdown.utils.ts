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

import { DOMSerializer, Fragment, Mark, Node, Slice } from '@tiptap/pm/model';
import { partition } from 'lodash';
import { createMarkdownReader, MarkdownContext } from './readMarkdown.utils';
import { TextRange } from './reviewAnchor.utils';
import { removeReviewMarkup } from './reviewMarkup.utils';
import { removeWidths } from './tableChanges.utils';

/** Something written around a range of the text, such as a comment. */
export interface MarkdownNote extends TextRange {
  before: string;
  after: string;
  /** Written after the block the range is in, on lines of its own. */
  isBlock?: boolean;
}

interface Style {
  /** Whether characters that could mean something in Markdown get a backslash. */
  isEscaped: boolean;
  lineBreak: string;
}

// Characters no text uses stand for the edges of a note while its block is written.
const FIRST_EDGE = 0xe000;
const MAX_NOTES = 3000;
const EDGE = /[\uE000-\uF8FF]/g;
const PADDING = /^([\s\uE000-\uF8FF]*)([\s\S]*?)([\s\uE000-\uF8FF]*)$/;
const PUNCTUATION = /[\\`*_[\]<>~&|#:@.)+!-]/g;
const LISTS = new Set(['bulletList', 'orderedList', 'taskList']);
const LIST_BREAK = '<!-- -->';
const WRAP: Record<string, string> = { bold: '**', italic: '*', strike: '~~' };
const BLOCK_BREAK = '\n\n';

const quote = (text: string) => text.replace(/["\\]/g, String.raw`\$&`);

/** Two lists of one kind in a row would read back as one. */
const isSameList = (left: Node | undefined, right: Node) =>
  left !== undefined && LISTS.has(left.type.name) && left.type === right.type;

const getChildren = (node: Node): Node[] => {
  const children: Node[] = [];
  node.forEach((child) => children.push(child));

  return children;
};

/** A run of `character` longer than any in the text, to put around it. */
const getFence = (text: string, character: string, shortest: number) => {
  const runs = text.match(new RegExp(`${character}+`, 'g')) ?? [];

  return character.repeat(
    Math.max(shortest, ...runs.map(({ length }) => length + 1))
  );
};

const indent = (text: string, width: number) =>
  text.replace(/\n(?=[^\n])/g, `\n${' '.repeat(width)}`);

const writeFenced = (info: string, text: string) => {
  const fence = getFence(text, '`', 3);

  return `${fence}${info}\n${text}\n${fence}`;
};

const writeLink = (label: string, { href, title }: Mark['attrs']) =>
  `[${label}](${href}${title ? ` "${quote(title)}"` : ''})`;

const writeInlineCode = (text: string) => {
  const fence = getFence(text, '`', 1);

  return fence.length > 1 ? `${fence} ${text} ${fence}` : `\`${text}\``;
};

export const createMarkdownWriter = (context: MarkdownContext) => {
  const { schema, names } = context;
  const read = createMarkdownReader(context);
  const serializer = DOMSerializer.fromSchema(schema);

  const toHtml = (content: Node[]) => {
    const container = document.createElement('div');
    container.append(serializer.serializeFragment(Fragment.from(content)));

    return container.innerHTML;
  };

  // Blocks hold blocks, so each writer finds the others here.
  const writers: Record<string, (node: Node, isEscaped: boolean) => string> =
    {};

  const writeHtml = (node: Node) =>
    toHtml([node]).replace(/\n/g, '&#10;').replace(/\{/g, '&#123;'); // style-guard-allow: a character code, not a colour

  const writeBlock = (node: Node, isEscaped: boolean): string =>
    writers[node.type.name]?.(node, isEscaped) ?? writeHtml(node);

  const writeBlocks = (nodes: Node[], isEscaped: boolean): string =>
    nodes
      .map((node, index) => {
        const gap = isSameList(nodes[index - 1], node)
          ? BLOCK_BREAK + LIST_BREAK + BLOCK_BREAK
          : BLOCK_BREAK;

        return (index > 0 ? gap : '') + writeBlock(node, isEscaped);
      })
      .join('');

  const writeMarked = (mark: Mark, nodes: Node[], text: string) => {
    const [, before, words, after] = PADDING.exec(text) ?? [];
    let written = toHtml(nodes);
    if (!words) {
      written = text;
    } else if (mark.type.name === 'code') {
      written = before + writeInlineCode(words) + after;
    } else if (mark.type.name === 'link') {
      written = before + writeLink(words, mark.attrs) + after;
    } else if (WRAP[mark.type.name]) {
      const wrap = WRAP[mark.type.name];
      written = before + wrap + words + wrap + after;
    }

    return written;
  };

  const writeLeaf = (node: Node, done: readonly Mark[], style: Style) => {
    if (node.type.name === 'hardBreak') {
      return style.lineBreak;
    }
    const text = node.text ?? toHtml([node]);
    const isPlain =
      !style.isEscaped ||
      !node.isText ||
      done.some(({ type }) => type.name === 'code');

    return isPlain ? text : text.replace(PUNCTUATION, String.raw`\$&`);
  };

  const writeInline = (
    nodes: Node[],
    style: Style,
    done: readonly Mark[] = []
  ): string => {
    let written = '';
    let index = 0;
    while (index < nodes.length) {
      const node = nodes[index];
      const mark = node.marks.find((item) => !item.isInSet(done));
      let end = index + 1;
      if (mark) {
        while (end < nodes.length && mark.isInSet(nodes[end].marks)) {
          end++;
        }
        const run = nodes.slice(index, end);
        written += writeMarked(
          mark,
          run,
          writeInline(run, style, mark.addToSet(done))
        );
      } else {
        written += writeLeaf(node, done, style);
      }
      index = end;
    }

    return written;
  };

  const writeText = (node: Node, isEscaped: boolean, lineBreak = '<br>') =>
    writeInline(getChildren(node), { isEscaped, lineBreak });

  const writeList = (node: Node, isEscaped: boolean) => {
    const items = getChildren(node).map((item, index) => {
      let marker = '- ';
      if (node.type.name === 'orderedList') {
        marker = `${(node.attrs.start ?? 1) + index}. `;
      }
      const box = item.attrs.checked ? '[x] ' : '[ ] ';
      const isTask = node.type.name === 'taskList';
      const blocks = getChildren(item);
      const text = blocks.map((block, position) => {
        const isTight = position > 0 && LISTS.has(block.type.name);
        const gap = isTight ? '\n' : BLOCK_BREAK;

        return (position > 0 ? gap : '') + writeBlock(block, isEscaped);
      });

      return (
        marker + (isTask ? box : '') + indent(text.join(''), marker.length)
      );
    });

    return items.join('\n');
  };

  const writeTable = (node: Node, isEscaped: boolean) => {
    const rows = getChildren(node).map(
      (row) =>
        `| ${getChildren(row)
          .map((cell) =>
            getChildren(cell)
              .map((block) => writeText(block, isEscaped))
              .join('<br>')
              .replace(/(?<!\\)\|/g, String.raw`\|`)
          )
          .join(' | ')} |`
    );
    const rule = `|${' --- |'.repeat(node.firstChild?.childCount ?? 0)}`;

    return [rows[0], rule, ...rows.slice(1)].join('\n');
  };

  const writeCatalogItem = ({ attrs: { kind, id, assetType } }: Node) => {
    const fqn = names.find((name) => name.id === id)?.fqn;
    // Without a name the reader may not open the item, or it is gone. Its id gives neither away.
    const reference =
      id && !fqn ? `id="${quote(id)}"` : `fqn="${quote(fqn ?? '')}"`;

    // A data asset is written as what it is. Lineage has to say what it is of, except for a table.
    const type = kind === 'lineage' && assetType ? `type="${assetType}" ` : '';
    const name = kind === 'table' ? assetType ?? kind : kind;

    return `::${name}{${type}${reference}}`;
  };

  const writeToggle = (node: Node, isEscaped: boolean) => {
    const [title, ...body] = getChildren(node);
    const text = writeBlocks(body, isEscaped);
    const fence = getFence(text, ':', 3);

    return `${fence}details[${writeText(title, isEscaped)}]\n${text}\n${fence}`;
  };

  const writeQuoted = (node: Node, isEscaped: boolean) =>
    writeBlocks(getChildren(node), isEscaped)
      .split('\n')
      .map((line) => `> ${line}`.trimEnd())
      .join('\n');

  Object.assign(writers, {
    paragraph: (node, isEscaped) => writeText(node, isEscaped, '\n'),
    heading: (node, isEscaped) =>
      `${'#'.repeat(node.attrs.level)} ${writeText(node, isEscaped)}`,
    bulletList: writeList,
    orderedList: writeList,
    taskList: writeList,
    blockquote: writeQuoted,
    callout: (node, isEscaped) =>
      `> [!${String(node.attrs.calloutType).toUpperCase()}]\n${writeQuoted(
        node,
        isEscaped
      )}`,
    horizontalRule: () => '---',
    articleRule: (node, isEscaped) =>
      `:::rule{level="${node.attrs.level}"}\n${writeText(
        node,
        isEscaped,
        '\n'
      )}\n:::`,
    agentNote: (node, isEscaped) =>
      `:::agents\n${writeText(node, isEscaped, '\n')}\n:::`,
    articleToggle: writeToggle,
    codeBlock: (node) =>
      writeFenced(node.attrs.language ?? '', node.textContent),
    verifiedQuery: (node) =>
      writeFenced(
        `sql verified question="${quote(node.attrs.question)}"`,
        node.textContent
      ),
    table: writeTable,
    catalogItem: writeCatalogItem,
    fileAttachment: ({ attrs }) => `![${attrs.alt ?? ''}](${attrs.url})`,
  } satisfies typeof writers);

  const isReadBack = (markdown: string, node: Node) => {
    const { doc } = read(markdown);

    return doc.childCount === 1 && doc.child(0).eq(node);
  };

  type Form = 'escaped' | 'html' | 'plain';
  // A block that did not change keeps its node, so only the one being edited is written again.
  const forms = new WeakMap<Node, { form: Form; markdown: string }>();

  /** Writes a block in the simplest way that reads back as the same block. */
  const getForm = (node: Node) => {
    let known = forms.get(node);
    if (!known) {
      const plain = writeBlock(node, false);
      const escaped = writeBlock(node, true);
      // Markdown has no widths. A table keeps its own when its Markdown is edited.
      const readable = removeWidths(node);
      if (isReadBack(plain, readable)) {
        known = { form: 'plain', markdown: plain };
      } else if (isReadBack(escaped, readable)) {
        known = { form: 'escaped', markdown: escaped };
      } else {
        known = { form: 'html', markdown: writeHtml(node) };
      }
      forms.set(node, known);
    }

    return known;
  };

  const addEdges = (node: Node, start: number, notes: MarkdownNote[]) => {
    const edges = notes
      .flatMap(({ from, to }, index) => [
        { at: from - start, character: FIRST_EDGE + index * 2 },
        { at: to - start, character: FIRST_EDGE + index * 2 + 1 },
      ])
      .sort(
        (left, right) => right.at - left.at || right.character - left.character
      );

    return edges.reduce((block, { at, character }) => {
      const place = block.resolve(at);
      const isStart = character % 2 === 0;
      const beside = isStart ? place.nodeAfter : place.nodeBefore;
      const text = schema.text(String.fromCharCode(character), beside?.marks);

      return block.replace(at, at, new Slice(Fragment.from(text), 0, 0));
    }, node);
  };

  const writeWithNotes = (node: Node, start: number, notes: MarkdownNote[]) => {
    const { form, markdown } = getForm(node);
    if (form === 'html' || notes.length === 0) {
      return markdown;
    }
    const noted = writeBlock(
      addEdges(node, start, notes),
      form === 'escaped'
    ).replace(EDGE, (character) => {
      const edge = character.charCodeAt(0) - FIRST_EDGE;
      const note = notes[Math.floor(edge / 2)];

      return edge % 2 === 0 ? note.before : note.after;
    });

    return removeReviewMarkup(noted) === markdown ? noted : markdown;
  };

  /** Writes an article's text, with what people wrote about it if that is given. */
  return (doc: Node, notes: MarkdownNote[] = []): string => {
    const [blockNotes, wordNotes] = partition(notes, 'isBlock');
    const parts: string[] = [];
    const addBlockNotes = (start: number, end: number) =>
      blockNotes
        .filter(({ from }) => from > start && from <= end)
        .forEach(({ after }) => parts.push(after));
    let previous: Node | undefined;
    addBlockNotes(-1, 0);
    doc.forEach((node, offset) => {
      const isBlank = node.type.name === 'paragraph' && node.childCount === 0;
      const start = offset + 1;
      const end = offset + node.nodeSize;
      if (!isBlank) {
        const own = wordNotes
          .filter(({ from, to }) => from >= start && to < end)
          .slice(0, MAX_NOTES);
        parts.push(
          ...(isSameList(previous, node) ? [LIST_BREAK] : []),
          writeWithNotes(node, start, own)
        );
        previous = node;
      }
      addBlockNotes(offset, end);
    });

    return parts.join(BLOCK_BREAK);
  };
};
