/*
 *  Copyright 2025 Collate.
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
import type { Meta, StoryObj } from '@storybook/react';
import type { CSSProperties } from 'react';
import type {
  TypographySize,
  TypographyWeight,
} from '../components/foundations/typography';
import { Typography } from '../components/foundations/typography';
import { SEMANTICS } from './component-semantics';

const meta = {
  title: 'Foundations/Typography',
  component: Typography,
  parameters: {
    layout: 'centered',
    docs: {
      description: {
        component: [
          SEMANTICS.Typography,
          '',
          '**Implementation note.**',
          'Typography styles its content through the `.prose` class.',
          '',
          '`styles/typography.css` applies its real rules via a *descendant*',
          'selector (`.prose :not(...)`), and every rule in that block is gated',
          'on an element type — `p`, `h1`-`h6`, `ol`, `ul`, `li`, `blockquote`,',
          '`a`, `code`, `pre`, `img`, `figure`, table elements. Those need a',
          'wrapper for the rule to match, so Typography renders',
          '`<div class="prose"><p>…</p></div>`.',
          '',
          '`span` and `div` are targeted by no such rule, so no wrapper is',
          'emitted and `prose` sits on the element itself. That keeps the',
          'computed text style identical — the element-level `.prose` layer',
          'only sets inherited properties — while letting inline text stay',
          'inline. A wrapper would make every `as="span"` a block element and,',
          'when nested, produce a `<div>` inside a `<span>`.',
          '',
          'Ellipsis and non-default quote variants always keep the wrapper:',
          'the former carries the truncation classes, the latter is also',
          'styled through a descendant selector.',
        ].join('\n'),
      },
    },
  },
  tags: ['autodocs'],
} satisfies Meta<typeof Typography>;

export default meta;
type Story = StoryObj<typeof meta>;

export const Default: Story = {
  args: {
    children: (
      <>
        <h1>Heading 1</h1>
        <p>
          This is a paragraph with <strong>bold text</strong> and{' '}
          <em>italic text</em>.
        </p>
      </>
    ),
  },
};

export const WithAsProp: Story = {
  name: "as='p' — keeps the .prose wrapper",
  render: () => <Typography as="p">Hello</Typography>,
};

export const WithAsAndClassName: Story = {
  name: "as='p' with className on the rendered element",
  render: () => (
    <Typography as="p" className="font-bold text-blue-600">
      Hello with className on the inner &lt;p&gt;
    </Typography>
  ),
};

export const Headings: StoryObj = {
  render: () => (
    <Typography>
      <h1>Heading 1</h1>
      <h2>Heading 2</h2>
      <h3>Heading 3</h3>
      <h4>Heading 4</h4>
      <h5>Heading 5</h5>
      <h6>Heading 6</h6>
    </Typography>
  ),
};

export const Paragraphs: StoryObj = {
  render: () => (
    <div style={{ maxWidth: 600 }}>
      <Typography>
        <p>
          Lorem ipsum dolor sit amet, consectetur adipiscing elit. Sed do
          eiusmod tempor incididunt ut labore et dolore magna aliqua.
        </p>
        <p>
          Ut enim ad minim veniam, quis nostrud exercitation ullamco laboris
          nisi ut aliquip ex ea commodo consequat.
        </p>
      </Typography>
    </div>
  ),
};

export const Lists: StoryObj = {
  render: () => (
    <div style={{ maxWidth: 400 }}>
      <Typography>
        <h3>Unordered List</h3>
        <ul>
          <li>Item one</li>
          <li>Item two</li>
          <li>
            Item three with nested items
            <ul>
              <li>Nested item 1</li>
              <li>Nested item 2</li>
            </ul>
          </li>
        </ul>
        <h3>Ordered List</h3>
        <ol>
          <li>First item</li>
          <li>Second item</li>
          <li>Third item</li>
        </ol>
      </Typography>
    </div>
  ),
};

export const Links: StoryObj = {
  render: () => (
    <div style={{ maxWidth: 400 }}>
      <Typography>
        <p>
          Visit the <a href="#">OpenMetadata documentation</a> to learn more
          about the platform.
        </p>
      </Typography>
    </div>
  ),
};

export const CodeBlocks: StoryObj = {
  render: () => (
    <div style={{ maxWidth: 500 }}>
      <Typography>
        <p>
          Use inline <code>code formatting</code> for short snippets.
        </p>
        <pre>
          <code>{`const greeting = "Hello, World!";
console.log(greeting);`}</code>
        </pre>
      </Typography>
    </div>
  ),
};

export const Blockquote: StoryObj = {
  render: () => (
    <div style={{ maxWidth: 500 }}>
      <Typography quoteVariant="default">
        <blockquote>
          <p>The only way to do great work is to love what you do.</p>
        </blockquote>
      </Typography>
    </div>
  ),
};

export const CenteredQuote: StoryObj = {
  render: () => (
    <div style={{ maxWidth: 500 }}>
      <Typography quoteVariant="centered-quote">
        <blockquote>
          <p>The only way to do great work is to love what you do.</p>
        </blockquote>
      </Typography>
    </div>
  ),
};

export const MinimalQuote: StoryObj = {
  render: () => (
    <div style={{ maxWidth: 500 }}>
      <Typography quoteVariant="minimal-quote">
        <blockquote>
          <p>The only way to do great work is to love what you do.</p>
        </blockquote>
      </Typography>
    </div>
  ),
};

export const DomStructure: StoryObj = {
  name: 'DOM structure — wrapper vs no wrapper',
  parameters: {
    docs: {
      description: {
        story:
          'Inspect these in the DOM panel. `span` and `div` render bare with ' +
          '`prose` on the element; `p` and the other prose-targeted elements ' +
          'keep the `<div class="prose">` wrapper so the descendant rules ' +
          'still match.',
      },
    },
  },
  render: () => (
    <div style={{ display: 'grid', gap: 16, maxWidth: 520 }}>
      <div>
        <code>as=&quot;span&quot;</code> →{' '}
        <code>&lt;span class=&quot;prose&quot;&gt;</code>
        <div>
          <Typography>no wrapper</Typography>
        </div>
      </div>
      <div>
        <code>as=&quot;div&quot;</code> →{' '}
        <code>&lt;div class=&quot;prose&quot;&gt;</code>
        <div>
          <Typography as="div">no wrapper</Typography>
        </div>
      </div>
      <div>
        <code>as=&quot;p&quot;</code> →{' '}
        <code>&lt;div class=&quot;prose&quot;&gt;&lt;p&gt;</code>
        <div>
          <Typography as="p">
            wrapper kept — .prose p sets its margins
          </Typography>
        </div>
      </div>
      <div>
        <code>ellipsis</code> → wrapper kept (carries the truncation classes)
        <div style={{ width: 200 }}>
          <Typography ellipsis>
            wrapper kept because ellipsis needs somewhere to clip
          </Typography>
        </div>
      </div>
    </div>
  ),
};

export const InlineFlow: StoryObj = {
  name: 'Inline flow — text stays in the sentence',
  parameters: {
    docs: {
      description: {
        story:
          'The reason `span` drops the wrapper. A block-level wrapper would ' +
          'push each Typography onto its own line, breaking any sentence that ' +
          'mixes plain text with emphasised fragments — activity-feed headers ' +
          'and form labels beside links are the common cases.',
      },
    },
  },
  render: () => (
    <p style={{ maxWidth: 460 }}>
      Updated by <Typography className="tw:font-semibold">Alice</Typography> in{' '}
      <Typography className="tw:font-semibold">Sales Pipeline</Typography> — all
      three fragments share one line.
    </p>
  ),
};

export const AsArticle: StoryObj = {
  name: "as='article' — inner element is article",
  render: () => (
    <div style={{ maxWidth: 500 }}>
      <Typography as="article">
        <h1>Article Title</h1>
        <p>
          This Typography component renders the inner element as an article.
        </p>
      </Typography>
    </div>
  ),
};

const ALL_SIZES: {
  value: TypographySize;
  px: number;
  lineHeight: number;
  letterSpacing?: string;
}[] = [
  { value: 'display-2xl', px: 72, lineHeight: 90, letterSpacing: '-2%' },
  { value: 'display-xl', px: 60, lineHeight: 72, letterSpacing: '-2%' },
  { value: 'display-lg', px: 48, lineHeight: 60, letterSpacing: '-2%' },
  { value: 'display-md', px: 36, lineHeight: 44, letterSpacing: '-2%' },
  { value: 'display-sm', px: 30, lineHeight: 38 },
  { value: 'display-xs', px: 24, lineHeight: 32 },
  { value: 'text-xl', px: 20, lineHeight: 30 },
  { value: 'text-lg', px: 18, lineHeight: 28 },
  { value: 'text-md', px: 16, lineHeight: 24 },
  { value: 'text-sm', px: 14, lineHeight: 20 },
  { value: 'text-xs', px: 12, lineHeight: 18 },
];

const ALL_WEIGHTS: {
  label: string;
  fontWeight: number;
  value: TypographyWeight;
}[] = [
  { label: 'Regular', fontWeight: 400, value: 'regular' },
  { label: 'Medium', fontWeight: 500, value: 'medium' },
  { label: 'Semibold', fontWeight: 600, value: 'semibold' },
  { label: 'Bold', fontWeight: 700, value: 'bold' },
];

const metaStyle: CSSProperties = {
  fontSize: '11px',
  color: '#98a2b3',
  fontWeight: 400,
  lineHeight: 1.4,
};
const thStyle: CSSProperties = {
  textAlign: 'left',
  padding: '0 48px 12px 0',
  fontWeight: 500,
  color: '#344054',
  fontSize: '12px',
};
const tdMetaStyle: CSSProperties = {
  padding: '20px 48px 20px 0',
  verticalAlign: 'top',
};

export const AllVariants: StoryObj = {
  name: 'All Variants',
  parameters: { layout: 'padded' },
  render: () => (
    <div style={{ padding: '32px', fontFamily: 'Inter, sans-serif' }}>
      <p
        style={{
          fontSize: '12px',
          color: '#667085',
          marginBottom: '24px',
          marginTop: 0,
        }}>
        Font size tokens and weight variants available on the{' '}
        <code style={{ fontSize: '11px' }}>Typography</code> component via{' '}
        <code style={{ fontSize: '11px' }}>size</code> and{' '}
        <code style={{ fontSize: '11px' }}>weight</code> props.
      </p>
      <table style={{ borderCollapse: 'collapse', width: '100%' }}>
        <thead>
          <tr>
            <th style={{ ...thStyle, paddingBottom: '12px' }}>
              <div>Size</div>
              <div style={metaStyle}>token / px</div>
            </th>
            {ALL_WEIGHTS.map(({ label, fontWeight }) => (
              <th key={label} style={{ ...thStyle, paddingBottom: '12px' }}>
                <div>{label}</div>
                <div style={metaStyle}>{fontWeight}</div>
              </th>
            ))}
          </tr>
        </thead>
        <tbody>
          {ALL_SIZES.map(({ value: size, px, lineHeight, letterSpacing }) => (
            <tr key={size} style={{ borderTop: '1px solid #f2f4f7' }}>
              <td style={{ ...tdMetaStyle, whiteSpace: 'nowrap' }}>
                <div
                  style={{
                    fontSize: '12px',
                    color: '#344054',
                    fontWeight: 500,
                  }}>
                  {size}
                </div>
                <div style={metaStyle}>Size: {px}px</div>
                <div style={metaStyle}>Line height: {lineHeight}px</div>
                {letterSpacing && (
                  <div style={metaStyle}>Letter spacing: {letterSpacing}</div>
                )}
              </td>
              {ALL_WEIGHTS.map(({ value: weight }) => (
                <td key={weight} style={tdMetaStyle}>
                  <Typography size={size} weight={weight}>
                    {size.startsWith('display')
                      ? `Display ${size.replace('display-', '')}`
                      : `Text ${size.replace('text-', '')}`}
                  </Typography>
                </td>
              ))}
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  ),
};

const LONG_TEXT =
  'This is a very long piece of text that will be truncated when the ellipsis prop is used. It keeps going and going to demonstrate the overflow behaviour of the Typography component with various ellipsis configurations.';

export const EllipsisSingleLine: StoryObj = {
  name: 'Ellipsis — single line (ellipsis={true})',
  render: () => (
    <div style={{ maxWidth: 300 }}>
      <Typography ellipsis as="p">
        {LONG_TEXT}
      </Typography>
    </div>
  ),
};

export const EllipsisMultiLine: StoryObj = {
  name: 'Ellipsis — multi-line (rows=3)',
  render: () => (
    <div style={{ maxWidth: 300 }}>
      <Typography as="p" ellipsis={{ rows: 3 }}>
        {LONG_TEXT}
      </Typography>
    </div>
  ),
};

export const EllipsisWithTooltip: StoryObj = {
  name: 'Ellipsis — with tooltip',
  render: () => (
    <div style={{ maxWidth: 300 }}>
      <Typography as="p" ellipsis={{ tooltip: LONG_TEXT }}>
        {LONG_TEXT}
      </Typography>
    </div>
  ),
};

export const EllipsisMultiLineWithTooltip: StoryObj = {
  name: 'Ellipsis — multi-line with tooltip (rows=2)',
  render: () => (
    <div style={{ maxWidth: 300 }}>
      <Typography as="p" ellipsis={{ rows: 2, tooltip: LONG_TEXT }}>
        {LONG_TEXT}
      </Typography>
    </div>
  ),
};

export const Colors: StoryObj = {
  name: 'Colors (color prop)',
  render: () => (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
      <Typography>Default</Typography>
      <Typography color="secondary">secondary</Typography>
      <Typography color="success">success</Typography>
      <Typography color="warning">warning</Typography>
      <Typography color="danger">danger</Typography>
      <Typography color="brand">brand</Typography>
    </div>
  ),
};

export const BrandEllipsisInLink: StoryObj = {
  name: 'Ellipsis — brand color inside a link',
  render: () => (
    <a href="#entity" style={{ display: 'block', maxWidth: 240 }}>
      <Typography ellipsis color="brand">
        {LONG_TEXT}
      </Typography>
    </a>
  ),
};
