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
import {
  compareDocuments,
  compareInRows,
  MarkedText,
} from './documentDiff.utils';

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

/** What is marked in a text, and then the text itself. */
const show = (text: MarkedText | undefined): string | undefined => {
  if (!text) {
    return undefined;
  }
  text.doc.check();
  const { doc, changes } = text;

  return changes
    .map(({ kind, from, to, isBlock }) =>
      isBlock
        ? `${kind} ${doc.nodeAt(from)?.type.name}`
        : `${kind} "${doc.textBetween(from, to, '|')}"`
    )
    .concat(doc.textBetween(0, doc.content.size, '|'))
    .join(', ');
};

const compareRows = (before: string, after: string) =>
  compareInRows(toDoc(before), toDoc(after)).map((row) => ({
    far: row.isFarFromChanges,
    count: row.blockCount,
    before: show(row.before),
    after: show(row.after),
    combined: show(row.combined),
  }));

const paragraphs = (...texts: string[]) =>
  texts.map((text) => `<p>${text}</p>`).join('');

describe('compareInRows', () => {
  it.each([
    ['paragraph', '<p>', '</p>'],
    ['table', '<table><tr><td><p>', '</p></td></tr></table>'],
  ])('marks the same moved word in both sides of a %s', (_, start, end) => {
    const [row] = compareRows(
      start + 'alpha beta' + end,
      start + 'beta alpha' + end
    );

    expect(row.before).toContain('removed "alpha "');
    expect(row.after).toContain('added " alpha"');
    expect(row.combined).toContain('removed "alpha "');
    expect(row.combined).toContain('added " alpha"');
  });

  it('gives each side its own words, with only its own changes marked', () => {
    expect(
      compareRows(
        '<p>Refunds take five days.</p>',
        '<p>Refunds take three days.</p>'
      )
    ).toEqual([
      {
        far: false,
        count: 1,
        before: 'removed "five", Refunds take five days.',
        after: 'added "three", Refunds take three days.',
        combined: 'removed "five", added "three", Refunds take fivethree days.',
      },
    ]);
  });

  it('leaves the later side unmarked when words were only removed', () => {
    const [row] = compareRows('<p>One two three</p>', '<p>One three</p>');

    expect(row.before).toMatch(/^removed ".*two.*", One two three$/);
    expect(row.after).toBe('One three');
  });

  it('keeps the formatting each side had', () => {
    const [row] = compareInRows(
      toDoc('<p>One two three</p>'),
      toDoc('<p>One <strong>two</strong> four</p>')
    );
    const hasBold = (text?: MarkedText) =>
      JSON.stringify(text?.doc.toJSON()).includes('bold');

    expect(hasBold(row.before)).toBe(false);
    expect(hasBold(row.after)).toBe(true);
  });

  it('puts a rewritten block across from what it replaced', () => {
    const rows = compareRows(
      '<p>Refunds take five days.</p>',
      '<p>Ask the owner first</p>'
    );

    expect(rows).toHaveLength(1);
    expect(rows[0].before).toBe(
      'removed "Refunds take five days.", Refunds take five days.'
    );
    expect(rows[0].after).toBe(
      'added "Ask the owner first", Ask the owner first'
    );
  });

  it('leaves the other side empty beside a new block', () => {
    const rows = compareRows('<p>Same</p>', '<p>Same</p><p>Brand new</p>');

    expect(rows[1].before).toBeUndefined();
    expect(rows[1].after).toBe('added "Brand new", Brand new');
  });

  it('marks words inside a table on each side, and keeps one table inline', () => {
    const table = (cell: string) =>
      `<table><tr><td><p>Raw data</p></td><td><p>${cell}</p></td></tr></table>`;
    const [row] = compareRows(
      table('Kept for five days'),
      table('Kept for ten days')
    );

    expect(row.before).toMatch(/^removed "five", /);
    expect(row.after).toMatch(/^added "ten", /);
    expect(row.combined).toMatch(
      /^removed "five", added "ten", Raw data\|Kept for fiveten days$/
    );
  });

  it('marks inserted and deleted rows without repeating the rest of the table', () => {
    const table = (...values: string[]) =>
      '<table>' +
      values.map((value) => '<tr><td><p>' + value + '</p></td></tr>').join('') +
      '</table>';
    const [row] = compareRows(table('Old', 'Keep'), table('Keep', 'New'));

    expect(row.combined).toBe('removed tableRow, added tableRow, Old|Keep|New');
    expect(row.before).toBe('removed tableRow, Old|Keep');
    expect(row.after).toBe('added tableRow, Keep|New');
  });

  it('keeps a replacement value in its original column', () => {
    const table = (value: string) =>
      `<table><tr><td>status</td><td>${value}</td></tr></table>`;
    const [row] = compareRows(table('pending'), table('approved'));

    expect(row.combined).toBe(
      'removed "pending", added "approved", status|pendingapproved'
    );
  });

  it('compares a one-cell row even when it has no words in common', () => {
    const [row] = compareRows(
      '<table><tr><td>45</td></tr></table>',
      '<table><tr><td>60</td></tr></table>'
    );

    expect(row.combined).toBe('removed "45", added "60", 4560');
  });

  it('keeps separate grids when the column count changes', () => {
    const [row] = compareRows(
      '<table><tr><td>status</td></tr></table>',
      '<table><tr><td>status</td><td>owner</td></tr></table>'
    );

    expect(row.combined).toContain('added table');
    expect(row.combined).toContain('removed table');
  });

  it('marks a block on both sides when only its formatting changed', () => {
    const [row] = compareRows('<p>One</p>', '<p><strong>One</strong></p>');

    expect(row.before).toBe('changed paragraph, One');
    expect(row.after).toBe('changed paragraph, One');
  });

  it('sets apart the unchanged blocks that are not next to a change', () => {
    const rows = compareRows(
      paragraphs('Alpha', 'Bravo', 'Charlie', 'Delta', 'One two'),
      paragraphs('Alpha', 'Bravo', 'Charlie', 'Delta', 'One three')
    );

    expect(rows.map(({ far, count, after }) => [far, count, after])).toEqual([
      [true, 3, 'Alpha|Bravo|Charlie'],
      [false, 1, 'Delta'],
      [false, 1, 'added "three", One three'],
    ]);
  });

  it('does not set apart a single block', () => {
    const rows = compareRows(
      paragraphs('Alpha', 'Bravo', 'One two'),
      paragraphs('Alpha', 'Bravo', 'One three')
    );

    expect(rows.some(({ far }) => far)).toBe(false);
  });

  it('keeps both table values inside a blockquote inline', () => {
    const quote = (days: number) =>
      `<blockquote><table><tr><td><p>Wait ${days} days</p></td></tr></table></blockquote>`;
    const [row] = compareRows(quote(1), quote(4));

    expect(row.combined).toContain('removed "1"');
    expect(row.combined).toContain('added "4"');
    expect(row.combined).toContain('Wait 14 days');
  });

  it('shows both starting numbers when only an ordered list is renumbered', () => {
    const ordered = (start: number) =>
      toDoc(
        `<ol start="${start}"><li><p>Check</p></li><li><p>Save</p></li></ol>`
      );
    const [row] = compareInRows(ordered(1), ordered(4));

    expect(row.isChanged).toBe(true);
    expect(row.before?.doc.firstChild?.attrs.start).toBe(1);
    expect(row.after?.doc.firstChild?.attrs.start).toBe(4);
    expect(row.combined.doc.childCount).toBe(2);
    expect(row.combined.doc.child(0).attrs.start).toBe(1);
    expect(row.combined.doc.child(1).attrs.start).toBe(4);
    expect(show(row.before)).toContain('removed "Check"');
    expect(show(row.after)).toContain('added "Check"');
  });

  it('keeps a list whole, so that its items keep their numbers', () => {
    const ordered = (...items: string[]) =>
      `<ol>${items.map((item) => `<li><p>${item}</p></li>`).join('')}</ol>`;
    const rows = compareRows(
      ordered('Alpha', 'Bravo', 'Charlie', 'One two'),
      ordered('Alpha', 'Bravo', 'Charlie', 'One three')
    );

    expect(rows).toHaveLength(1);
    expect(rows[0].before).toBe('removed "two", Alpha|Bravo|Charlie|One two');
  });
});
