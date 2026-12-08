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
import { describe, expect, it } from 'vitest';
import type { ContextCardRow } from './context-card.types';
import {
  collapsePath,
  formatCompactNumber,
  formatStatusTime,
  getVisiblePills,
  getVisibleRows,
  splitChips,
  stripMarkdown,
} from './context-card.utils';

const NOW = Date.UTC(2026, 11, 3, 12, 0, 0);
const MINUTE = 60_000;
const HOUR = 60 * MINUTE;
const DAY = 24 * HOUR;

describe('collapsePath', () => {
  it('keeps up to three segments as they are', () => {
    expect(collapsePath(['sample_data', 'ecommerce_db', 'shopify'])).toEqual([
      { label: 'sample_data' },
      { label: 'ecommerce_db' },
      { label: 'shopify' },
    ]);
  });

  it('keeps the first and the last two of a deeper path, with the full path behind …', () => {
    expect(
      collapsePath([
        'snowflake_prod',
        'ecommerce_db',
        'shopify',
        'dim_address_clean',
        'address',
      ])
    ).toEqual([
      { label: 'snowflake_prod' },
      {
        label:
          'snowflake_prod / ecommerce_db / shopify / dim_address_clean / address',
        isCollapsed: true,
      },
      { label: 'dim_address_clean' },
      { label: 'address' },
    ]);
  });

  it('drops empty segments before deciding to collapse', () => {
    expect(collapsePath(['a', '', ' ', 'b', 'c'])).toHaveLength(3);
    expect(collapsePath([])).toEqual([]);
  });
});

describe('stripMarkdown', () => {
  it('returns the visible text of markdown on one line', () => {
    expect(
      stripMarkdown(
        '# Orders\n\nThe **cleaned** [orders](https://x.io) table, see `id`.\n\n- one\n- two'
      )
    ).toBe('Orders The cleaned orders table, see id. one two');
  });

  it('keeps underscores inside names', () => {
    expect(stripMarkdown('Built from dim_address_clean and _raw_ rows')).toBe(
      'Built from dim_address_clean and raw rows'
    );
  });

  it('decodes HTML entities', () => {
    expect(stripMarkdown('<p>Sales &amp; Marketing</p>')).toBe(
      'Sales & Marketing'
    );
    expect(stripMarkdown('<p>x &lt; 5 &quot;rows&quot;</p>')).toBe(
      'x < 5 "rows"'
    );
  });

  it('keeps a decoded tag as text', () => {
    expect(stripMarkdown('&lt;b&gt;not bold&lt;/b&gt;')).toBe(
      '<b>not bold</b>'
    );
  });

  it('keeps text after a bare less-than sign', () => {
    expect(stripMarkdown('rows where start_date<end_date')).toBe(
      'rows where start_date<end_date'
    );
    expect(stripMarkdown('a <b c')).toBe('a <b c');
  });

  it('spaces block boundaries but not inline tags', () => {
    expect(stripMarkdown('<p>first</p><p>second</p>')).toBe('first second');
    expect(stripMarkdown('<p><strong>Bold</strong> then more</p>')).toBe(
      'Bold then more'
    );
    expect(stripMarkdown('Hello <em>world</em>!')).toBe('Hello world!');
    expect(stripMarkdown('a<strong>b</strong>c')).toBe('abc');
  });

  it('is empty when only markup remains', () => {
    expect(stripMarkdown('<p></p>')).toBe('');
    expect(stripMarkdown('![logo](a.png)\n\n---\n')).toBe('');
    expect(stripMarkdown('&nbsp; \n ')).toBe('');
    expect(stripMarkdown(undefined)).toBe('');
    expect(stripMarkdown(null)).toBe('');
  });
});

describe('formatCompactNumber', () => {
  it('compacts thousands and millions and keeps the exact value', () => {
    expect(formatCompactNumber(1240, 'en-US')).toEqual({
      text: '1.2K',
      exact: '1,240',
    });
    expect(formatCompactNumber(1_250_000, 'en-US')).toEqual({
      text: '1.3M',
      exact: '1,250,000',
    });
  });

  it('leaves small numbers as they are', () => {
    expect(formatCompactNumber(12, 'en-US')).toEqual({
      text: '12',
      exact: '12',
    });
    expect(formatCompactNumber(0, 'en-US')).toEqual({ text: '0', exact: '0' });
  });
});

describe('formatStatusTime', () => {
  it('is relative under 7 days', () => {
    expect(formatStatusTime(NOW - 40 * MINUTE, 'en-US', NOW)?.text).toBe(
      '40 min. ago'
    );
    expect(
      formatStatusTime(NOW - 2 * HOUR - 59 * MINUTE, 'en-US', NOW)?.text
    ).toBe('2 hr. ago');
    expect(formatStatusTime(NOW - 3 * DAY, 'en-US', NOW)?.text).toBe(
      '3 days ago'
    );
    expect(
      formatStatusTime(NOW - 6 * DAY - 23 * HOUR, 'en-US', NOW)?.text
    ).toBe('6 days ago');
  });

  it('says now under a minute', () => {
    expect(formatStatusTime(NOW - 20_000, 'en-US', NOW)?.text).toBe('now');
  });

  it('is a date from 7 days on', () => {
    const time = new Date(NOW - 7 * DAY);

    expect(formatStatusTime(time, 'en-US', NOW)?.text).toBe(
      new Intl.DateTimeFormat('en-US', { dateStyle: 'medium' }).format(time)
    );
  });

  it('carries the exact date and time for the tooltip', () => {
    const time = new Date(NOW - 40 * MINUTE);

    expect(formatStatusTime(time.toISOString(), 'en-US', NOW)?.exact).toBe(
      new Intl.DateTimeFormat('en-US', {
        dateStyle: 'medium',
        timeStyle: 'short',
      }).format(time)
    );
  });

  it('gives nothing for a value that is not a date', () => {
    expect(formatStatusTime('not a date', 'en-US', NOW)).toBeUndefined();
  });
});

describe('getVisiblePills', () => {
  it('hides pills whose value is missing, then keeps at most four', () => {
    const visible = getVisiblePills([
      { label: 'Rows', value: 14200 },
      { label: 'Empty', value: '' },
      { label: 'Null', value: null },
      { label: 'Columns', value: 12 },
      { label: 'Zero', value: 0 },
      { label: 'Usage', value: 'Low' },
      { label: 'Fifth', value: 'dropped' },
    ]);

    expect(visible.map((pill) => pill.label)).toEqual([
      'Rows',
      'Columns',
      'Zero',
      'Usage',
    ]);
  });

  it('keeps loading and failed facts, which have no value yet', () => {
    expect(
      getVisiblePills([
        { label: 'Tests', isLoading: true },
        { label: 'Last run', unavailableReason: 'Request failed' },
      ])
    ).toHaveLength(2);
  });
});

describe('getVisibleRows', () => {
  const owner: ContextCardRow = {
    kind: 'people',
    id: 'owner',
    label: 'Owner',
    people: [],
    showWhenEmpty: true,
  };
  const experts: ContextCardRow = {
    kind: 'people',
    id: 'experts',
    label: 'Experts',
    people: [],
  };
  const tags: ContextCardRow = {
    kind: 'chips',
    id: 'tags',
    label: 'Tags',
    chips: [{ id: 'pii', name: 'PII', node: 'PII' }],
  };
  const domain: ContextCardRow = {
    kind: 'custom',
    id: 'domain',
    label: 'Domain',
    content: 'Sales',
  };

  it('keeps an empty owner row but hides other empty people rows', () => {
    expect(getVisibleRows([owner, experts]).map((row) => row.id)).toEqual([
      'owner',
    ]);
  });

  it('hides empty rows before taking the first two in order', () => {
    expect(
      getVisibleRows([
        experts,
        { ...tags, chips: [] },
        { ...domain, content: null },
        tags,
        owner,
        domain,
      ]).map((row) => row.id)
    ).toEqual(['tags', 'owner']);
  });
});

describe('splitChips', () => {
  it('shows two chips and hides the rest', () => {
    const chips = ['a', 'b', 'c', 'd', 'e'].map((name) => ({
      id: name,
      name,
      node: name,
    }));
    const { shown, hidden } = splitChips(chips);

    expect(shown.map((chip) => chip.name)).toEqual(['a', 'b']);
    expect(hidden.map((chip) => chip.name)).toEqual(['c', 'd', 'e']);
  });
});
