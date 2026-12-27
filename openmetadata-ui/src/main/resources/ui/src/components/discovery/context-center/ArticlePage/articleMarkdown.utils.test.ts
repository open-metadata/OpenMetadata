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
import { EntityType } from '../../../../enums/entity.enum';
import { getArticleExtensions } from './articleExtensions';
import { CatalogName } from './articleMarkdown.types';
import { writeFrontMatter } from './frontMatter.utils';
import { createMarkdownReader } from './readMarkdown.utils';
import { createMarkdownWriter, MarkdownNote } from './writeMarkdown.utils';

const schema = getSchema(getArticleExtensions(((key: string) => key) as never));
const names: CatalogName[] = [
  { kind: 'metric', id: 'm1', fqn: 'late_rate' },
  { kind: 'table', id: 't1', fqn: 'svc."a.b".loans' },
  { kind: 'table', id: 'd1', assetType: EntityType.DASHBOARD, fqn: 'bi.risk' },
  {
    kind: 'table',
    id: 'a1',
    assetType: EntityType.AI_APPLICATION,
    fqn: 'Assistant',
  },
];
const context = { schema, names, images: new Map() };
const read = createMarkdownReader(context);
const write = createMarkdownWriter(context);

const toDoc = (html: string): Node =>
  BlockParser.fromSchema(schema).parse(
    new DOMParser().parseFromString(html, 'text/html').body
  );

/** Every block of the block menu, and the Markdown it has. */
const BLOCKS: [string, string, string][] = [
  ['text', '<p>Plain text</p>', 'Plain text'],
  ['heading', '<h2>Purpose</h2>', '## Purpose'],
  ['small heading', '<h3>Scope</h3>', '### Scope'],
  ['bulleted list', '<ul><li><p>a</p></li><li><p>b</p></li></ul>', '- a\n- b'],
  [
    'numbered list',
    '<ol><li><p>a</p></li><li><p>b</p></li></ol>',
    '1. a\n2. b',
  ],
  [
    'to-do',
    '<ul data-type="taskList"><li data-type="taskItem" data-checked="false"><p>a</p></li><li data-type="taskItem" data-checked="true"><p>b</p></li></ul>',
    '- [ ] a\n- [x] b',
  ],
  ['quote', '<blockquote><p>Said</p></blockquote>', '> Said'],
  ['divider', '<hr>', '---'],
  [
    'rule',
    '<div data-type="rule" data-level="never">Join back</div>',
    ':::rule{level="never"}\nJoin back\n:::',
  ],
  [
    'verified query',
    '<div data-type="query" data-question="How &quot;late&quot;?"><pre>SELECT 1\n  FROM t</pre></div>',
    '```sql verified question="How \\"late\\"?"\nSELECT 1\n  FROM t\n```',
  ],
  [
    'agent note',
    '<div data-type="agents">Cite this</div>',
    ':::agents\nCite this\n:::',
  ],
  [
    'callout',
    '<div data-type="callout" data-calloutType="warning"><p>Careful</p></div>',
    '> [!WARNING]\n> Careful',
  ],
  [
    'toggle',
    '<div data-type="toggle"><p>Title</p><p>One</p><p>Two</p></div>',
    ':::details[Title]\nOne\n\nTwo\n:::',
  ],
  [
    'code',
    '<pre><code class="language-python">a = 1\n\nb = 2</code></pre>',
    '```python\na = 1\n\nb = 2\n```',
  ],
  [
    'table',
    '<table><tr><th><p>A</p></th><th><p>B</p></th></tr><tr><td><p>1|2</p></td><td><p></p></td></tr></table>',
    '| A | B |\n| --- | --- |\n| 1\\|2 |  |',
  ],
  [
    'image',
    '<div data-type="file-attachment" data-url="https://x.y/a.png" data-mimetype="image" data-is-image="true" data-alt="A chart"></div>',
    '![A chart](https://x.y/a.png)',
  ],
  [
    'image nobody chose yet',
    '<div data-type="file-attachment" data-url="" data-mimetype="image" data-is-image="true"></div>',
    '![]()',
  ],
  [
    'metric',
    '<div data-type="catalog-item" data-kind="metric" data-id="m1"></div>',
    '::metric{fqn="late_rate"}',
  ],
  [
    'lineage of an item with quotes in its name',
    '<div data-type="catalog-item" data-kind="lineage" data-id="t1"></div>',
    '::lineage{fqn="svc.\\"a.b\\".loans"}',
  ],
  [
    'data asset that is not a table',
    '<div data-type="catalog-item" data-kind="table" data-asset-type="aiApplication" data-id="a1"></div>',
    '::aiApplication{fqn="Assistant"}',
  ],
  [
    'lineage of something that is not a table',
    '<div data-type="catalog-item" data-kind="lineage" data-asset-type="dashboard" data-id="d1"></div>',
    '::lineage{type="dashboard" fqn="bi.risk"}',
  ],
  [
    'data asset the reader may not open',
    '<div data-type="catalog-item" data-kind="table" data-asset-type="dashboard" data-id="secret"></div>',
    '::dashboard{id="secret"}',
  ],
  [
    'item the reader may not open',
    '<div data-type="catalog-item" data-kind="term" data-id="secret"></div>',
    '::term{id="secret"}',
  ],
  [
    'item nobody chose yet',
    '<div data-type="catalog-item" data-kind="quality"></div>',
    '::quality{fqn=""}',
  ],
];

describe('an article as Markdown', () => {
  it.each(BLOCKS)('writes and reads a %s', (_, html, markdown) => {
    const doc = toDoc(html);

    expect(write(doc)).toBe(markdown);
    expect(read(markdown).doc.toJSON()).toEqual(doc.toJSON());
    expect(read(markdown).errors).toEqual([]);
  });

  it.each([
    [
      'formats',
      '<p>a <strong>b <em>c</em></strong> <s>d</s> <code>e*</code></p>',
    ],
    ['a link', '<p>See <a href="https://x.y/a">the page</a> now</p>'],
    ['an address that is not a link', '<p>https://x.y/a</p>'],
    ['spaces inside bold text', '<p>a<strong> b </strong>c</p>'],
    ['text that looks like a heading', '<p># not a heading</p>'],
    ['text that looks like a list', '<p>- not a list</p>'],
    ['text that looks like a rule', '<p>:::rule{level="must"}</p>'],
    [
      'text that looks like formatting',
      '<p>2 *3* 4 and `x` &amp;amp; &lt;b&gt;</p>',
    ],
    [
      'a mention',
      '<p>Ask <a data-type="mention" data-id="u1" data-label="ana" href="/users/ana">@ana</a> first</p>',
    ],
    ['text that looks like a suggestion', '<p>Use {--x--} here</p>'],
    [
      'code that looks like a comment',
      '<pre><code>{==a==}{&gt;&gt;b&lt;&lt;}</code></pre>',
    ],
    ['code that holds a fence', '<pre><code>```\na\n```</code></pre>'],
    ['a line break', '<p>One<br>Two</p>'],
    ['a line break in a heading', '<h2>One<br>Two</h2>'],
    [
      'a nested list',
      '<ul><li><p>a</p><ol><li><p>b</p></li></ol></li><li><p>c</p></li></ul>',
    ],
    ['a list item with two paragraphs', '<ul><li><p>a</p><p>b</p></li></ul>'],
    ['a list that starts later', '<ol start="4"><li><p>a</p></li></ol>'],
    [
      'two lists in a row',
      '<ul><li><p>a</p></li></ul><ul><li><p>b</p></li></ul>',
    ],
    [
      'a to-do list after a list',
      '<ul><li><p>a</p></li></ul><ul data-type="taskList"><li data-type="taskItem" data-checked="true"><p>b</p></li></ul>',
    ],
    [
      'a rule inside a toggle',
      '<div data-type="toggle"><p>T</p><div data-type="rule" data-level="must">R</div></div>',
    ],
    [
      'a cell with two paragraphs',
      '<table><tr><th><p>A</p><p>B</p></th></tr></table>',
    ],
    [
      'a wide cell',
      '<table><tr><th colspan="2"><p>A</p></th></tr><tr><td><p>1</p></td><td><p>2</p></td></tr></table>',
    ],
    [
      'a file',
      '<div data-type="file-attachment" data-url="/f/1" data-filename="a.pdf" data-filesize="12" data-mimetype="application/pdf" data-is-image="false"></div>',
    ],
    [
      'a rule with nothing in it',
      '<div data-type="rule" data-level="must"></div>',
    ],
  ])('loses nothing of %s', (_, html) => {
    const doc = toDoc(html);

    expect(read(write(doc)).doc.toJSON()).toEqual(doc.toJSON());
  });

  it('separates two lists only where they would become one', () => {
    const list = '<ul><li><p>a</p></li></ul>';

    expect(write(toDoc(`${list}${list}<ol><li><p>b</p></li></ol>`))).toBe(
      '- a\n\n<!-- -->\n\n- a\n\n1. b'
    );
  });

  it('keeps the order and the borders of all blocks together', () => {
    const doc = toDoc(BLOCKS.map(([, html]) => html).join(''));

    expect(read(write(doc)).doc.toJSON()).toEqual(doc.toJSON());
  });

  it('leaves out what comes before the text', () => {
    expect(read('---\ntitle: A\n---\n\nText').doc.toJSON()).toEqual(
      toDoc('<p>Text</p>').toJSON()
    );
  });

  it.each([
    ['List<String> of names', '<p>List&lt;String&gt; of names</p>'],
    [
      '<tenant> and **bold**\n<b>not bold</b>',
      '<p>&lt;tenant&gt; and <strong>bold</strong><br>&lt;b&gt;not bold&lt;/b&gt;</p>',
    ],
    ['Map<table> and <a>', '<p>Map&lt;table&gt; and &lt;a&gt;</p>'],
    ['<div>\nText\n</div>', '<p>&lt;div&gt;<br>Text</p><p>&lt;/div&gt;</p>'],
    ['a <!-- note --> b', '<p>a &lt;!-- note --&gt; b</p>'],
    ['- <id>\n- b', '<ul><li><p>&lt;id&gt;</p></li><li><p>b</p></li></ul>'],
  ])('keeps what is in angle brackets as text: %j', (source, html) => {
    expect(read(source).doc.toJSON()).toEqual(toDoc(html).toJSON());
  });

  it('takes only its own front matter off a piece of Markdown', () => {
    const own = writeFrontMatter({
      title: 'A: b',
      status: 'draft',
      version: '0.1',
      owner: '',
      assets: [],
    });

    expect(read(`${own}Text`, true).doc.textContent).toBe('Text');
    expect(read('---\nNote: keep\n---\nText', true).doc.textContent).toBe(
      'Note: keepText'
    );
  });

  it('keeps what is known of an image its address does not say', () => {
    const image =
      '<div data-type="file-attachment" data-url="/a/1" data-filename="a.png" data-filesize="9" data-mimetype="image/png" data-is-image="true" data-alt="Old"></div>';
    const known = {
      ...context,
      images: new Map([
        [
          '/a/1',
          {
            'data-filename': 'a.png',
            'data-filesize': '9',
            'data-mimetype': 'image/png',
          },
        ],
      ]),
    };

    expect(createMarkdownWriter(known)(toDoc(image))).toBe('![Old](/a/1)');
    expect(createMarkdownReader(known)('![New](/a/1)').doc.toJSON()).toEqual(
      toDoc(image.replace('Old', 'New')).toJSON()
    );
  });
});

describe('Markdown that cannot be read', () => {
  it.each([
    [
      '---\na: b\n---\n\nText\n\n:::chart\nx\n:::',
      { line: 7, problem: 'unknown-block', name: 'chart' },
    ],
    [
      'a\n\n::table{fqn="nope"}',
      { line: 3, problem: 'not-in-catalog', name: 'nope' },
    ],
    ['::graph{fqn="a"}', { line: 1, problem: 'unknown-block', name: 'graph' }],
    [
      'a\n\n:::rule{level="must"}\nText',
      { line: 3, problem: 'not-closed', name: 'rule' },
    ],
    ['a\n\n```sql\nSELECT 1', { line: 3, problem: 'not-closed', name: 'code' }],
    [
      ':::details[T]\na\n\n::table{fqn="nope"}\n:::',
      { line: 4, problem: 'not-in-catalog', name: 'nope' },
    ],
  ])('says which line is wrong and keeps the text: %j', (source, error) => {
    const { doc, errors } = read(source);
    const kept = doc.textBetween(0, doc.content.size, '\n', '\n');

    expect(errors).toEqual([error]);
    expect(kept).toContain(error.name === 'code' ? 'SELECT 1' : error.name);
  });

  it('starts a block right after a line of text', () => {
    expect(read('Text\n:::agents\nNote\n:::\nMore').doc.toJSON()).toEqual(
      toDoc('<p>Text</p><div data-type="agents">Note</div><p>More</p>').toJSON()
    );
  });

  it('asks for names it does not know yet', () => {
    expect(
      read('::metric{fqn="late_rate"}\n\n::term{fqn="Late"}').missing
    ).toEqual([{ kind: 'term', fqn: 'Late' }]);
  });
});

describe('comments and suggestions in Markdown', () => {
  const note = (doc: Node, words: string, before: string, after: string) => {
    let from = -1;
    doc.descendants((node, position) => {
      const index = node.isText ? node.text?.indexOf(words) ?? -1 : -1;
      from = index >= 0 ? position + index : from;
    });

    return { from, to: from + words.length, before, after };
  };

  it.each([
    ['<p>The old words</p>', 'old', 'The {--old--}{++new++} words'],
    [
      '<p>The <strong>old</strong> words</p>',
      'old',
      'The {--**old**--}{++new++} words',
    ],
    [
      '<ul><li><p>a</p></li><li><p>old b</p></li></ul>',
      'old',
      '- a\n- {--old--}{++new++} b',
    ],
    [
      '<table><tr><th><p>old</p></th></tr></table>',
      'old',
      '| {--old--}{++new++} |\n| --- |',
    ],
    [
      '<pre><code>x = old</code></pre>',
      'old',
      '```\nx = {--old--}{++new++}\n```',
    ],
  ])('shows a suggestion in place: %s', (html, words, markdown) => {
    const doc = toDoc(html);
    const written = write(doc, [note(doc, words, '{--', '--}{++new++}')]);

    expect(written).toBe(markdown);
    expect(read(written).doc.toJSON()).toEqual(doc.toJSON());
  });

  it('shows several in one block', () => {
    const doc = toDoc('<p>One two three</p>');
    const notes: MarkdownNote[] = [
      note(doc, 'One', '{==', '==}{>>Ana: Why?<<}'),
      note(doc, 'three', '{--', '--}'),
    ];

    expect(write(doc, notes)).toBe('{==One==}{>>Ana: Why?<<} two {--three--}');
  });
});
