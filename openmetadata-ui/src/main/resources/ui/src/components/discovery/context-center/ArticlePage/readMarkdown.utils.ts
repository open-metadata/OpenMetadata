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

import { DOMParser as BlockParser, Node, Schema } from '@tiptap/pm/model';
import { escape } from 'lodash';
import { Marked, RendererExtension, Token, Tokens } from 'marked';
import { EntityType } from '../../../../enums/entity.enum';
import {
  CATALOG_KINDS,
  CatalogItemKey,
  CatalogKind,
} from '../../../BlockEditor/Extensions/ArticleBlocks/catalogItem.types';
import {
  getItemType,
  isAssetType,
} from '../../../BlockEditor/Extensions/ArticleBlocks/catalogItem.utils';
import {
  CatalogName,
  CatalogReference,
  MarkdownError,
} from './articleMarkdown.types';
import { removeReviewMarkup } from './reviewMarkup.utils';

export interface MarkdownContext {
  schema: Schema;
  names: CatalogName[];
  /** What is known of each image besides its address, which is all Markdown keeps of it. */
  images: ReadonlyMap<string, Record<string, string>>;
}

export interface MarkdownDocument {
  doc: Node;
  errors: MarkdownError[];
  /** Names nobody has looked up yet, or that are not in the catalog. */
  missing: CatalogReference[];
}

interface ContainerToken extends Tokens.Generic {
  kind: 'agents' | 'details' | 'rule';
  level: string;
  title: Token[];
  tokens: Token[];
}

const FRONT_MATTER = /^---\n(?:[\s\S]*?\n)?---[ \t]*(?:\n|$)/;
/** Exactly what `writeFrontMatter` writes. */
const OWN_FRONT_MATTER =
  /^---\ntitle: .*\nstatus: .*\nversion: .*\nowner: .*\nassets: .*\n---[ \t]*(?:\n|$)/;
/** The block HTML that is written here: what separates two lists, and a block Markdown lacks. */
const HTML_BLOCK =
  /^(?:<!-- -->|<(p|pre|table|div|ul|ol|h[1-6]|blockquote)(?: [^\n]*)?>[^\n]*<\/\1>)[ \t]*(?:\n+|$)/;
const LINE_BREAK = /^<br *\/?>/i;
const CONTAINER =
  /^(:{3,})(rule|agents|details)(?:\[(.*)\])?(?:\{level="(\w+)"\})?[ \t]*\n(?:([\s\S]*?)\n)?\1(?!:)[ \t]*(?:\n+|$)/;
const ITEM =
  /^::(\w+)\{(?:type="(\w+)" )?(fqn|id)="((?:[^"\\]|\\.)*)"\}[ \t]*(?:\n+|$)/;
const CALLOUT = /^> ?\[!(\w+)\][ \t]*(?:\n((?:>.*(?:\n|$))*)|$)\n*/;
// The parser has taken the backslashes out of what follows a fence, so the last quote ends it.
const QUERY = /^sql verified(?: question="(.*)")?$/;
const FENCE_END = /(?:^|\n)[ \t]*(`{3,}|~{3,})[ \t]*\n*$/;
const CALLOUT_TYPES = new Set(['note', 'info', 'tip', 'warning', 'danger']);
const KNOWN_CONTAINERS = new Set(['rule', 'agents', 'details']);

const unquote = (text = '') => text.replace(/\\(.)/g, '$1');

/**
 * Tells the parser where a paragraph has to end for a block. It gets the text without its first
 * character, so only a match after a line break is sure to be the start of a line.
 */
const findStart = (pattern: RegExp) => (source: string) => {
  const index = source.search(pattern);

  return index < 0 ? undefined : index + 1;
};

const isCatalogKind = (kind: string): kind is CatalogKind =>
  CATALOG_KINDS.some((known) => known === kind);

interface ItemLine {
  raw: string;
  item: Omit<CatalogItemKey, 'id'>;
  by: string;
  value: string;
}

/** A table is stored without its type, as every block was at first. */
const toAssetType = (type?: string) =>
  isAssetType(type) && type !== EntityType.TABLE ? type : undefined;

/** A line such as `::dashboard{fqn="…"}`, or nothing when it names no kind of item. */
const readItem = (line: string): ItemLine | undefined => {
  const [raw = '', name = '', of, by = '', value] = ITEM.exec(line) ?? [];
  const isLineage = name === 'lineage';
  let item: ItemLine['item'] | undefined;
  if (isCatalogKind(name) && (!of || (isLineage && isAssetType(of)))) {
    item = { kind: name, assetType: toAssetType(of) };
  } else if (isAssetType(name) && !of) {
    item = { kind: 'table', assetType: toAssetType(name) };
  }

  return raw && item ? { raw, item, by, value: unquote(value) } : undefined;
};

export const isSameItem = (left: CatalogReference, right: CatalogReference) =>
  left.fqn === right.fqn && getItemType(left) === getItemType(right);

const countLines = (text: string) => text.split('\n').length - 1;

const toAttributes = (attributes: Record<string, string>) =>
  Object.entries(attributes)
    .map(([name, value]) => ` ${name}="${escape(value)}"`)
    .join('');

const code: RendererExtension = {
  name: 'code',
  renderer: ({ text, lang = '' }) => {
    const query = QUERY.exec(lang);
    const language = lang ? ` class="language-${escape(lang)}"` : '';

    return query
      ? `<div data-type="query" data-question="${escape(
          query[1]
        )}"><pre>${escape(text)}</pre></div>`
      : `<pre><code${language}>${escape(text)}</code></pre>`;
  },
};

/** The words of an item in a tight list are no paragraph, which is what makes blocks of images. */
const toParagraph = (token: Token): Token =>
  token.type === 'text' &&
  'tokens' in token &&
  token.tokens?.some(({ type }) => type === 'image')
    ? { ...token, type: 'paragraph' }
    : token;

/** A list whose items are partly to-dos is several lists in the editor. */
const list: RendererExtension = {
  name: 'list',
  renderer({ items, ordered, start }) {
    const isTask = (item?: Tokens.ListItem) => Boolean(item?.task);
    const [open, close] = ordered
      ? [`<ol start="${Number(start) || 1}">`, '</ol>']
      : ['<ul>', '</ul>'];

    return (items as Tokens.ListItem[])
      .map((item, index, all) => {
        const task = isTask(item);
        const isFirst = index === 0 || isTask(all[index - 1]) !== task;
        const isLast =
          index === all.length - 1 || isTask(all[index + 1]) !== task;
        const attributes = task
          ? ` data-type="taskItem" data-checked="${Boolean(item.checked)}"`
          : '';
        const before = task ? '<ul data-type="taskList">' : open;
        const after = task ? '</ul>' : close;

        return [
          isFirst ? before : '',
          `<li${attributes}>`,
          this.parser.parse(item.tokens.map(toParagraph), item.loose),
          '</li>',
          isLast ? after : '',
        ].join('');
      })
      .join('');
  },
};

const createParagraph = (
  images: MarkdownContext['images']
): RendererExtension => ({
  name: 'paragraph',
  // An image is a block of its own here, wherever it stands in the Markdown.
  renderer({ tokens = [] }) {
    const parts: string[] = [];
    let text: Token[] = [];
    const endText = () => {
      if (text.length > 0) {
        parts.push(`<p>${this.parser.parseInline(text)}</p>`);
      }
      text = [];
    };
    tokens.forEach((token) => {
      if (token.type === 'image') {
        endText();
        const known = images.get(token.href) ?? { 'data-mimetype': 'image' };
        const attributes = {
          ...known,
          'data-type': 'file-attachment',
          'data-url': token.href,
          'data-is-image': 'true',
          ...(token.text && { 'data-alt': token.text }),
        };
        parts.push(`<div${toAttributes(attributes)}></div>`);
      } else {
        text.push(token);
      }
    });
    endText();

    return parts.join('');
  },
});

const createParser = ({ names, images }: MarkdownContext) =>
  new Marked({
    gfm: true,
    breaks: true,
    // Any other HTML stays as text: read as HTML, it would lose what is in the angle brackets, as
    // in `List<String>` or `<tenant>`.
    tokenizer: {
      html(source) {
        const [raw] = HTML_BLOCK.exec(source) ?? [];

        return raw
          ? { type: 'html', raw, text: raw, block: true, pre: false }
          : undefined;
      },
      tag(source) {
        const [raw] = LINE_BREAK.exec(source) ?? [];

        return raw
          ? {
              type: 'html',
              raw,
              text: raw,
              block: false,
              inLink: false,
              inRawBlock: false,
            }
          : undefined;
      },
    },
    extensions: [
      code,
      list,
      createParagraph(images),
      {
        name: 'container',
        level: 'block',
        start: findStart(/\n:::/),
        tokenizer(source) {
          const match = CONTAINER.exec(source);
          if (!match) {
            return undefined;
          }
          const [raw, , kind, title = '', level = 'must', body = ''] = match;

          return {
            type: 'container',
            raw,
            kind,
            level,
            title: this.lexer.inlineTokens(title),
            tokens:
              kind === 'details'
                ? this.lexer.blockTokens(body, [])
                : this.lexer.inlineTokens(body),
          };
        },
        renderer(token) {
          const { kind, level, title, tokens } = token as ContainerToken;
          if (kind === 'details') {
            const heading = this.parser.parseInline(title);

            return `<div data-type="toggle"><p>${heading}</p>${this.parser.parse(
              tokens
            )}</div>`;
          }
          const attributes = kind === 'rule' ? ` data-level="${level}"` : '';

          return `<div data-type="${kind}"${attributes}>${this.parser.parseInline(
            tokens
          )}</div>`;
        },
      },
      {
        name: 'catalogItem',
        level: 'block',
        start: findStart(/\n::\w/),
        tokenizer(source) {
          const line = readItem(source);
          if (!line) {
            return undefined;
          }
          const { raw, item, by, value: fqn } = line;
          const id =
            by === 'id'
              ? fqn
              : names.find((name) => isSameItem(name, { ...item, fqn }))?.id;

          // A name that is not known stays as text, so that nothing the person wrote is lost.
          return id !== undefined || !fqn
            ? { type: 'catalogItem', raw, ...item, id }
            : undefined;
        },
        renderer: ({ kind, id, assetType }) =>
          `<div data-type="catalog-item"${toAttributes({
            'data-kind': kind,
            ...(id && { 'data-id': id }),
            ...(assetType && { 'data-asset-type': assetType }),
          })}></div>`,
      },
      {
        name: 'callout',
        level: 'block',
        start: findStart(/\n> ?\[!/),
        tokenizer(source) {
          const [raw, name = '', body = ''] = CALLOUT.exec(source) ?? [];
          const kind = name.toLowerCase();

          return raw && CALLOUT_TYPES.has(kind)
            ? {
                type: 'callout',
                raw,
                kind,
                tokens: this.lexer.blockTokens(body.replace(/^> ?/gm, ''), []),
              }
            : undefined;
        },
        renderer({ kind, tokens = [] }) {
          const content = this.parser.parse(tokens) || '<p></p>';

          return `<div data-type="callout" data-calloutType="${kind}">${content}</div>`;
        },
      },
    ],
  });

const findTextErrors = (text: string, line: number): MarkdownError[] =>
  text.split('\n').flatMap((content, index) => {
    const [, colons, name] = /^(:{2,})(\w+)/.exec(content) ?? [];
    const item = readItem(content);
    let problem: MarkdownError['problem'] = 'unknown-block';
    if (item) {
      problem = 'not-in-catalog';
    } else if (colons?.length > 2 && KNOWN_CONTAINERS.has(name)) {
      problem = 'not-closed';
    }

    return colons
      ? [
          {
            line: line + index,
            problem,
            name: item?.value ?? name,
          },
        ]
      : [];
  });

/** Indented code has no fence to close. */
const isFenceClosed = (raw: string) =>
  !/^ {0,3}(`{3}|~{3})/.test(raw) ||
  (countLines(raw.trimEnd()) > 0 && FENCE_END.test(raw));

const findErrors = (tokens: Token[], firstLine: number): MarkdownError[] => {
  let line = firstLine;

  return tokens.flatMap((token) => {
    const start = line;
    line += countLines(token.raw);
    if (token.type === 'paragraph') {
      return findTextErrors(token.raw, start);
    }
    if (token.type === 'container' && token.kind === 'details') {
      return findErrors(token.tokens ?? [], start + 1);
    }
    const isOpenFence = token.type === 'code' && !isFenceClosed(token.raw);

    return isOpenFence
      ? [{ line: start, problem: 'not-closed' as const, name: 'code' }]
      : [];
  });
};

const readReference = (line: string): CatalogReference | undefined => {
  const read = readItem(line);

  return read?.by === 'fqn' && read.value
    ? { ...read.item, fqn: read.value }
    : undefined;
};

const findMissing = (source: string, names: CatalogName[]) =>
  source.split('\n').flatMap((line): CatalogReference[] => {
    const reference = readReference(line);
    const isMissing =
      reference && !names.some((name) => isSameItem(name, reference));

    return isMissing ? [reference] : [];
  });

/**
 * Reads Markdown as an article's text. What it cannot read stays as text and is reported. A piece
 * of Markdown may start with a line that only looks like front matter, which then stays.
 */
export const createMarkdownReader = (context: MarkdownContext) => {
  const parser = createParser(context);
  const blocks = BlockParser.fromSchema(context.schema);

  return (source: string, isPiece = false): MarkdownDocument => {
    const text = removeReviewMarkup(source.replace(/\r\n?/g, '\n'));
    const pattern = isPiece ? OWN_FRONT_MATTER : FRONT_MATTER;
    const frontMatter = pattern.exec(text)?.[0] ?? '';
    const body = text.slice(frontMatter.length);
    const tokens = parser.lexer(body);
    const html = parser.parser(tokens);
    const page = new DOMParser().parseFromString(html, 'text/html');

    return {
      doc: blocks.parse(page.body),
      errors: findErrors(tokens, countLines(frontMatter) + 1),
      // Also in suggested blocks, which are not in the text itself.
      missing: findMissing(source, context.names),
    };
  };
};
