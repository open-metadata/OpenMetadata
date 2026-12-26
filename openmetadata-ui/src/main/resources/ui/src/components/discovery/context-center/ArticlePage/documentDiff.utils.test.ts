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
import { getSchema } from '@tiptap/core';
import { DOMParser as BlockParser, Node } from '@tiptap/pm/model';
import { getArticleExtensions } from './articleExtensions';
import { compareDocuments } from './documentDiff.utils';

const schema = getSchema(getArticleExtensions(((key: string) => key) as never));

const toDoc = (html: string): Node =>
  BlockParser.fromSchema(schema).parse(
    new DOMParser().parseFromString(html, 'text/html').body
  );

/** The combined text, with [-removed-], [+added+] and [~changed blocks~] in it. */
const compare = (before: string | undefined, after: string) => {
  const { doc, changes, blocks } = compareDocuments(
    before === undefined ? undefined : toDoc(before),
    toDoc(after)
  );
  doc.check();

  return {
    doc,
    marked: changes.map(({ kind, from, to, isBlock }) =>
      isBlock
        ? `${kind} ${doc.nodeAt(from)?.type.name}`
        : `${kind} "${doc.textBetween(from, to, '|')}"`
    ),
    counts: [blocks.added.length, blocks.changed.length, blocks.removed.length],
  };
};

const list = (...items: string[]) =>
  `<ul>${items.map((item) => `<li><p>${item}</p></li>`).join('')}</ul>`;

describe('compareDocuments', () => {
  it('finds nothing in the same text', () => {
    const { marked, counts } = compare('<p>Same</p>', '<p>Same</p>');

    expect(marked).toEqual([]);
    expect(counts).toEqual([0, 0, 0]);
  });

  it('marks only the words that differ, and keeps the removed ones in place', () => {
    const { doc, marked, counts } = compare(
      '<p>Refunds take five days.</p>',
      '<p>Refunds take <strong>three</strong> days.</p>'
    );

    expect(doc.textContent).toBe('Refunds take fivethree days.');
    expect(marked).toEqual(['removed "five"', 'added "three"']);
    expect(counts).toEqual([0, 1, 0]);
  });

  it('shows a removed list item inside its list', () => {
    const { doc, marked, counts } = compare(
      list('First', 'Second', 'Third'),
      list('First', 'Third')
    );

    expect(doc.childCount).toBe(1);
    expect(doc.textContent).toBe('FirstSecondThird');
    expect(marked).toEqual(['removed "Second"']);
    expect(counts).toEqual([0, 0, 1]);
  });

  it('keeps two lists apart that follow each other', () => {
    const { doc } = compare(
      '<p>Text</p>',
      `<p>Text</p>${list('a')}${list('b')}`
    );

    expect(doc.childCount).toBe(3);
  });

  it('treats lines with other words as one removed and one added', () => {
    const { marked, counts } = compare(
      '<p>Refunds take five days.</p>',
      '<p>Ask the owner first</p>'
    );

    expect(marked).toEqual([
      'removed "Refunds take five days."',
      'added "Ask the owner first"',
    ]);
    expect(counts).toEqual([1, 0, 1]);
  });

  it('finds the changed words inside a nested block', () => {
    const { marked } = compare(
      '<div data-type="toggle"><p>Title</p><p>One two</p></div>',
      '<div data-type="toggle"><p>Title</p><p>One three</p></div>'
    );

    expect(marked).toEqual(['removed "two"', 'added "three"']);
  });

  it('marks a table as a whole', () => {
    const table = (cell: string) =>
      `<table><tr><td><p>${cell}</p></td></tr></table>`;

    expect(compare(table('a'), table('b')).marked).toEqual(['changed table']);
  });

  it('shows another catalog item as one removed and one added', () => {
    const item = (id: string) =>
      `<div data-type="catalog-item" data-kind="metric" data-id="${id}"></div>`;

    expect(compare(item('a'), item('b')).marked).toEqual([
      'removed catalogItem',
      'added catalogItem',
    ]);
  });

  it('marks a line whose words stayed and whose setting changed', () => {
    const rule = (level: string) =>
      `<div data-type="rule" data-level="${level}">Mask it</div>`;

    expect(compare(rule('must'), rule('never')).marked).toEqual([
      'changed articleRule',
    ]);
  });

  it('marks everything in the first version, without counting blank lines', () => {
    const { marked, counts } = compare(undefined, '<p>One</p><p></p><hr>');

    expect(marked).toEqual(['added "One"', 'added horizontalRule']);
    expect(counts).toEqual([2, 0, 0]);
  });
});
