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
import type { ReactNode } from 'react';
import { useState } from 'react';
import { fireEvent, render, screen, within } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { Table } from '../../../icons';
import {
  setOwnerHrefResolver,
  setOwnerRenderer,
} from '../owner/owner-renderer';
import { ContextCard } from './context-card';
import type {
  ContextCardFamily,
  ContextCardRow,
  ContextCardTone,
} from './context-card.types';

const NOW = new Date('2026-12-03T12:00:00Z');

// Built straight from Intl, so a wrong unit or rounding in the component's
// time path cannot also produce the expected text.
const relative = (amount: number, unit: Intl.RelativeTimeFormatUnit) =>
  new Intl.RelativeTimeFormat(undefined, {
    numeric: 'auto',
    style: 'short',
  }).format(amount, unit);
const MINUTE = 60_000;
const DAY = 24 * 60 * MINUTE;

const people = (count: number) =>
  Array.from({ length: count }, (_, index) => ({
    id: `user-${index}`,
    name: `user${index}`,
    displayName: `User ${index}`,
    type: 'user',
  }));

const chips = (names: string[]) =>
  names.map((name) => ({ id: name, name, node: <span>{name}</span> }));

const ownerRow = (count: number): ContextCardRow => ({
  kind: 'people',
  id: 'owner',
  label: 'Owner',
  people: people(count),
  showWhenEmpty: true,
});

// jsdom does no layout, so a clamped description is modelled by giving every
// element more scroll height than client height.
const mockClamped = (isClamped: boolean) => {
  vi.spyOn(HTMLElement.prototype, 'scrollHeight', 'get').mockReturnValue(
    isClamped ? 60 : 40
  );
  vi.spyOn(HTMLElement.prototype, 'clientHeight', 'get').mockReturnValue(40);
};

const pillValue = (label: string) =>
  within(
    screen
      .getAllByTestId('context-card-pill')
      .find((pill) => pill.textContent?.startsWith(`${label}:`)) as HTMLElement
  ).getByTestId('context-card-pill-value');

afterEach(() => {
  vi.restoreAllMocks();
  vi.useRealTimers();
});

describe('ContextCard surface', () => {
  it('draws a 356 px soft card with an outline edge and no inner scroll', () => {
    render(<ContextCard family="data" />);
    const card = screen.getByTestId('context-card');

    expect(screen.getByTestId('context-card-frame')).toHaveClass(
      'tw:w-89',
      'tw:rounded-3xl',
      'tw:shadow-lg'
    );
    expect(card).toHaveClass(
      'tw:w-full',
      'tw:p-4.5',
      'tw:rounded-3xl',
      'tw:bg-surface',
      'tw:outline-1',
      'tw:-outline-offset-1',
      'tw:outline-secondary'
    );
    expect(card.className).not.toMatch(/ring|overflow-(auto|scroll)|max-h/);
    // The raw --color-* theme variables resolve to nothing in light mode,
    // which silently drops the whole gradient.
    expect(card.className).not.toContain('var(--color-');
  });

  it.each<[ContextCardFamily, string]>([
    ['data', 'blue'],
    ['service', 'gray-blue'],
    ['governance', 'blue-light'],
    ['people', 'purple'],
    ['quality', 'indigo'],
    ['ai', 'fuchsia'],
    ['app', 'pink'],
  ])('washes the %s family in utility-%s', (family, color) => {
    render(
      <ContextCard family={family}>
        <ContextCard.Header icon={Table} title="orders" />
      </ContextCard>
    );

    expect(screen.getByTestId('context-card').className).toContain(
      `var(--tw-color-utility-${color}-50)_0,var(--tw-background-color-surface)_120px`
    );
    expect(screen.getByTestId('context-card-icon-tile')).toHaveClass(
      `tw:bg-utility-${color}-100`,
      `tw:text-utility-${color}-600`
    );
    // A -50 tile is the wash's own colour and disappears against it in light mode.
    expect(screen.getByTestId('context-card-icon-tile')).not.toHaveClass(
      `tw:bg-utility-${color}-50`
    );
  });

  it.each<ContextCardTone>(['error', 'warning', 'success'])(
    'lets the %s tone override the family colour',
    (tone) => {
      render(
        <ContextCard family="quality" tone={tone}>
          <ContextCard.Header icon={Table} title="zip_in_range" />
        </ContextCard>
      );

      expect(screen.getByTestId('context-card').className).toContain(
        `var(--tw-color-utility-${tone}-50)`
      );
      expect(screen.getByTestId('context-card').className).not.toContain(
        'utility-indigo'
      );
      expect(screen.getByTestId('context-card-icon-tile')).toHaveClass(
        `tw:bg-utility-${tone}-100`
      );
    }
  );

  it('renders on its own, without a trigger or overlay', () => {
    render(
      <ContextCard family="data">
        <ContextCard.Header title="orders" />
      </ContextCard>
    );

    expect(screen.getByText('orders')).toBeVisible();
    expect(document.querySelector('[data-placement]')).toBeNull();
  });
});

describe('ContextCard.Status', () => {
  beforeEach(() => {
    vi.useFakeTimers({ toFake: ['Date'] });
    vi.setSystemTime(NOW);
  });

  it('shows the phrase and a relative time under 7 days', () => {
    const time = new Date(NOW.getTime() - 40 * MINUTE);
    render(
      <ContextCard.Status label="2 tests failing" status="error" time={time} />
    );

    expect(screen.getByText('2 tests failing')).toBeInTheDocument();
    expect(screen.getByText(relative(-40, 'minute'))).toHaveAttribute(
      'dateTime',
      time.toISOString()
    );
    expect(screen.getByTestId('context-card-status-dot')).toHaveAttribute(
      'data-status',
      'error'
    );
  });

  it('shows a date from 7 days on', () => {
    const time = new Date(NOW.getTime() - 9 * DAY);
    render(
      <ContextCard.Status label="Approved" status="success" time={time} />
    );

    expect(
      screen.getByText(
        new Intl.DateTimeFormat(undefined, { dateStyle: 'medium' }).format(time)
      )
    ).toBeInTheDocument();
  });

  it('leaves the time out when it is missing or not a date', () => {
    render(<ContextCard.Status label="Running" status="brand" time="soon" />);

    expect(screen.getByText('Running')).toBeInTheDocument();
    expect(document.querySelector('time')).toBeNull();
  });
});

describe('ContextCard.Header', () => {
  it('shows the title on one line, ellipsized, with no tooltip', () => {
    render(
      <ContextCard.Header
        icon={Table}
        title="fact_customer_lifetime_value_by_region_and_channel_monthly_snapshot"
      />
    );
    const title = screen.getByText(
      'fact_customer_lifetime_value_by_region_and_channel_monthly_snapshot'
    );

    expect(title).toHaveClass('tw:truncate');
    expect(title.closest('button')).toBeNull();
  });

  it('shows a path of up to three segments in full', () => {
    render(
      <ContextCard.Header
        path={['sample_data', 'ecommerce_db', 'shopify']}
        title="dim_address"
      />
    );
    const path = screen.getByTestId('context-card-path');

    expect(path).toHaveTextContent('sample_dataecommerce_dbshopify');
    expect(screen.queryByTestId('context-card-path-collapsed')).toBeNull();
  });

  it('caps each path segment at 120 px', () => {
    render(
      <ContextCard.Header path={['a_very_long_service_name']} title="t" />
    );

    expect(screen.getByText('a_very_long_service_name')).toHaveClass(
      'tw:max-w-30'
    );
  });

  it('names the entity type on the icon tile', () => {
    render(
      <ContextCard.Header icon={Table} title="orders" typeLabel="Table" />
    );

    expect(screen.getByRole('img', { name: 'Table' })).toBeInTheDocument();
  });

  it('names the entity type on a node icon too', () => {
    render(
      <ContextCard.Header
        icon={<span>AJ</span>}
        title="Aaron Johnson"
        typeLabel="User"
      />
    );

    expect(screen.getByRole('img', { name: 'User' })).toHaveTextContent('AJ');
  });

  it('draws a logo in the family tile in place of the glyph', () => {
    render(
      <ContextCard.Header
        icon={Table}
        iconSrc="/logos/snowflake.svg"
        title="snowflake_prod"
        typeLabel="Database Service"
      />
    );
    const tile = screen.getByRole('img', { name: 'Database Service' });

    expect(within(tile).getByTestId('context-card-icon-logo')).toHaveAttribute(
      'src',
      '/logos/snowflake.svg'
    );
    expect(tile.querySelector('svg')).toBeNull();
  });

  it('falls back to the glyph when the logo fails to load', () => {
    render(
      <ContextCard.Header
        icon={Table}
        iconSrc="/logos/missing.svg"
        title="snowflake_prod"
      />
    );

    fireEvent.error(screen.getByTestId('context-card-icon-logo'));

    expect(screen.queryByTestId('context-card-icon-logo')).toBeNull();
    expect(
      screen.getByTestId('context-card-icon-tile').querySelector('svg')
    ).not.toBeNull();
  });

  it('draws a badge beside the title, and none without one', () => {
    const { rerender } = render(
      <ContextCard.Header
        title="Aaron Johnson"
        titleBadge={<span>Admin</span>}
      />
    );

    expect(screen.getByTestId('context-card-title')).toHaveTextContent(
      'Aaron Johnson'
    );
    expect(screen.getByTestId('context-card-title-badge')).toHaveTextContent(
      'Admin'
    );

    rerender(<ContextCard.Header title="Aaron Johnson" />);

    expect(screen.queryByTestId('context-card-title-badge')).toBeNull();
  });

  it('takes a control as its title, such as a link to a profile', () => {
    render(
      <ContextCard.Header
        title={
          <a data-card-control href="/users/aaron">
            Aaron Johnson
          </a>
        }
      />
    );

    expect(screen.getByRole('link', { name: 'Aaron Johnson' })).toHaveAttribute(
      'href',
      '/users/aaron'
    );
  });

  it('draws a node icon (an avatar) without the family tile', () => {
    render(
      <ContextCard.Header
        icon={<span data-testid="avatar">AJ</span>}
        title="Aaron"
      />
    );

    expect(screen.getByTestId('avatar')).toBeInTheDocument();
    expect(screen.queryByTestId('context-card-icon-tile')).toBeNull();
  });
});

describe('ContextCard.Description', () => {
  it('shows the visible text of markdown, two lines at most', () => {
    render(<ContextCard.Description text="**Cleaned** address dimension." />);

    expect(screen.getByTestId('context-card-description')).toHaveTextContent(
      'Cleaned address dimension.'
    );
    expect(screen.getByTestId('context-card-description')).toHaveClass(
      'tw:line-clamp-2'
    );
  });

  it('offers View more to the details page only when the text is clamped', () => {
    mockClamped(true);
    render(
      <ContextCard.Description text="Long text" viewMoreHref="/table/orders" />
    );

    expect(screen.getByTestId('context-card-view-more')).toHaveAttribute(
      'href',
      '/table/orders'
    );
    expect(screen.getByText('label.view-more')).toBeInTheDocument();
  });

  it('has no View more when the text fits', () => {
    mockClamped(false);
    render(
      <ContextCard.Description text="Short" viewMoreHref="/table/orders" />
    );

    expect(screen.queryByTestId('context-card-view-more')).toBeNull();
  });

  it('calls onViewMore', () => {
    mockClamped(true);
    const onViewMore = vi.fn();
    render(
      <ContextCard.Description text="Long text" onViewMore={onViewMore} />
    );
    fireEvent.click(screen.getByTestId('context-card-view-more'));

    expect(onViewMore).toHaveBeenCalledTimes(1);
  });
});

describe('ContextCard.Pills', () => {
  it('shows "Label: value" pills, four at most', () => {
    render(
      <ContextCard.Pills
        pills={[
          { label: 'A', value: 'a' },
          { label: 'B', value: 'b' },
          { label: 'C', value: 'c' },
          { label: 'D', value: 'd' },
          { label: 'E', value: 'e' },
        ]}
      />
    );

    expect(
      screen.getAllByTestId('context-card-pill').map((pill) => pill.textContent)
    ).toEqual(['A:a', 'B:b', 'C:c', 'D:d']);
  });

  it('compacts numbers, with no tooltip', () => {
    render(
      <ContextCard.Pills
        pills={[
          { label: 'Rows', value: 1240 },
          { label: 'Columns', value: 12 },
        ]}
      />
    );
    const rows = pillValue('Rows');

    expect(rows).toHaveTextContent(
      new Intl.NumberFormat(undefined, {
        notation: 'compact',
        maximumFractionDigits: 1,
      }).format(1240)
    );
    expect(rows.closest('button')).toBeNull();
    expect(pillValue('Columns')).toHaveTextContent('12');
  });

  it('shows a date value as relative time under 7 days, and a date after that', () => {
    vi.useFakeTimers({ toFake: ['Date'] });
    vi.setSystemTime(NOW);
    const ran = new Date(NOW.getTime() - 3 * DAY);
    const modified = new Date(NOW.getTime() - 30 * DAY);
    render(
      <ContextCard.Pills
        pills={[
          { label: 'Ran', value: ran },
          { label: 'Modified', value: modified },
        ]}
      />
    );

    expect(pillValue('Ran')).toHaveTextContent(relative(-3, 'day'));
    expect(pillValue('Ran').querySelector('time')).toHaveAttribute(
      'dateTime',
      ran.toISOString()
    );
    expect(pillValue('Modified')).toHaveTextContent(
      new Intl.DateTimeFormat(undefined, { dateStyle: 'medium' }).format(
        modified
      )
    );
    vi.useRealTimers();
  });

  it('hides a pill whose date is invalid', () => {
    render(
      <ContextCard.Pills
        pills={[
          { label: 'Ran', value: new Date(Number.NaN) },
          { label: 'Rows', value: 3 },
        ]}
      />
    );

    expect(
      screen.getAllByTestId('context-card-pill').map((pill) => pill.textContent)
    ).toEqual(['Rows:3']);
  });

  it('caps a pill at 200 px and ellipsizes a long value', () => {
    render(
      <ContextCard.Pills
        pills={[
          {
            label: 'Prefix',
            value: 's3://company-lake-prod/raw/events/clickstream/2026/',
          },
        ]}
      />
    );

    expect(screen.getByTestId('context-card-pill')).toHaveClass('tw:max-w-50');
    expect(pillValue('Prefix')).toHaveClass('tw:truncate');
  });

  it('colours a value that needs attention', () => {
    render(
      <ContextCard.Pills
        pills={[
          { label: 'Health', value: '2 failed', tone: 'error' },
          { label: 'Usage', value: 'Low' },
        ]}
      />
    );

    expect(pillValue('Health')).toHaveClass('tw:text-error-primary');
    expect(pillValue('Usage')).toHaveClass('tw:text-primary');
  });

  it('links a value to the page of what it names, but not a failed one', () => {
    render(
      <ContextCard.Pills
        pills={[
          { label: 'Tier', value: 'Tier1', href: '/tags/Tier.Tier1' },
          { label: 'Usage', value: 'Low' },
          { label: 'Owner', href: '/users/a', unavailableReason: 'Forbidden' },
        ]}
      />
    );

    const link = screen.getByRole('link', { name: 'Tier1' });

    expect(link).toHaveAttribute('href', '/tags/Tier.Tier1');
    expect(screen.getAllByRole('link')).toHaveLength(1);
    expect(pillValue('Usage').closest('a')).toBeNull();
  });

  it('renders nothing when every value is missing', () => {
    render(<ContextCard.Pills pills={[{ label: 'Rows', value: undefined }]} />);

    expect(screen.queryByTestId('context-card-pills')).toBeNull();
  });
});

describe('ContextCard.Rows', () => {
  it('shows two rows at most', () => {
    render(
      <ContextCard.Rows
        rows={[
          ownerRow(1),
          { kind: 'chips', id: 'tags', label: 'Tags', chips: chips(['PII']) },
          { kind: 'custom', id: 'domain', label: 'Domain', content: 'Sales' },
        ]}
      />
    );

    expect(
      screen
        .getAllByTestId('context-card-row-label')
        .map((label) => label.textContent)
    ).toEqual(['Owner', 'Tags']);
  });

  it('draws the dashed rule above the rows only when a row shows', () => {
    const { container, rerender } = render(
      <ContextCard.Rows rows={[ownerRow(1)]} />
    );

    expect(container.querySelector('.tw\\:border-dashed')).not.toBeNull();

    rerender(
      <ContextCard.Rows
        rows={[{ kind: 'people', id: 'experts', label: 'Experts', people: [] }]}
      />
    );

    expect(container.querySelector('.tw\\:border-dashed')).toBeNull();
    expect(container).toBeEmptyDOMElement();
  });

  it('shows one owner with avatar and name', () => {
    render(<ContextCard.Rows rows={[ownerRow(1)]} />);

    expect(screen.getByTestId('context-card-row-owner')).toHaveTextContent(
      'User 0'
    );
  });

  it('stacks up to three owner avatars and collapses the rest into +N', () => {
    render(<ContextCard.Rows rows={[ownerRow(5)]} />);
    const row = screen.getByTestId('context-card-row-owner');

    expect(within(row).getAllByTestId('avatar-group-item')).toHaveLength(3);
    expect(row).toHaveTextContent('+2');
  });

  it('shows two chips, then +N naming the rest', () => {
    render(
      <ContextCard.Rows
        rows={[
          {
            kind: 'chips',
            id: 'tags',
            label: 'Tags',
            chips: chips([
              'PII.Sensitive',
              'Tier.Tier1',
              'Customer',
              'Finance',
              'Marketing',
            ]),
          },
        ]}
      />
    );
    const row = screen.getByTestId('context-card-row-tags');

    expect(row).toHaveTextContent('PII.Sensitive');
    expect(row).toHaveTextContent('Tier.Tier1');
    expect(row).not.toHaveTextContent('Customer');
    expect(screen.getByTestId('context-card-chips-more')).toHaveTextContent(
      '+3'
    );
  });
});

describe('ContextCard.Code', () => {
  it('shows a query on one line, ellipsized, on the pill surface', () => {
    render(
      <ContextCard.Code>
        {'SELECT customer_id,\n  SUM(total)\nFROM orders'}
      </ContextCard.Code>
    );
    const code = screen.getByTestId('context-card-code');

    expect(code.tagName).toBe('CODE');
    expect(code).toHaveTextContent(
      'SELECT customer_id, SUM(total) FROM orders'
    );
    expect(code).toHaveClass(
      'tw:truncate',
      'tw:font-mono',
      'tw:bg-secondary',
      'tw:border-secondary'
    );
  });

  it.each([undefined, '', '   '])('renders nothing for %j', (text) => {
    render(<ContextCard.Code>{text}</ContextCard.Code>);

    expect(screen.queryByTestId('context-card-code')).toBeNull();
  });
});

describe('ContextCard.Visual', () => {
  it('wraps badges in a row by default', () => {
    render(
      <ContextCard.Visual>
        <span>VARCHAR(10)</span>
      </ContextCard.Visual>
    );

    expect(screen.getByTestId('context-card-visual')).toHaveClass(
      'tw:flex-wrap',
      'tw:items-center'
    );
  });

  it('stacks full-width visuals in a column', () => {
    render(
      <ContextCard.Visual direction="col">
        <span>bar</span>
      </ContextCard.Visual>
    );

    expect(screen.getByTestId('context-card-visual')).toHaveClass(
      'tw:flex-col',
      'tw:items-stretch'
    );
  });
});

describe('ContextCard.Pager', () => {
  it('shows the position and dims the arrows at the ends', () => {
    const { rerender } = render(
      <ContextCard.Pager
        label="2 failing tests"
        page={1}
        total={2}
        onPageChange={vi.fn()}
      />
    );

    expect(screen.getByTestId('context-card-pager-position')).toHaveTextContent(
      '1 / 2'
    );
    expect(screen.getByTestId('context-card-pager-previous')).toBeDisabled();
    expect(screen.getByTestId('context-card-pager-next')).toBeEnabled();

    rerender(
      <ContextCard.Pager
        label="2 failing tests"
        page={2}
        total={2}
        onPageChange={vi.fn()}
      />
    );

    expect(screen.getByTestId('context-card-pager-previous')).toBeEnabled();
    expect(screen.getByTestId('context-card-pager-next')).toBeDisabled();
  });

  it('moves one item at a time', () => {
    const onPageChange = vi.fn();
    render(
      <ContextCard.Pager page={2} total={3} onPageChange={onPageChange} />
    );
    fireEvent.click(screen.getByTestId('context-card-pager-next'));
    fireEvent.click(screen.getByTestId('context-card-pager-previous'));

    expect(onPageChange.mock.calls).toEqual([[3], [1]]);
  });
});

// One test per example on the design's edge-case board.
// The card is a read-only preview inside a hover card: nothing in it may open
// another popover or tooltip. View more (a clamped description) and the pager
// are its only controls.
describe('ContextCard.Strip', () => {
  it('shows below the card, outside its surface, and tints the frame', () => {
    render(
      <ContextCard family="data">
        <ContextCard.Header title="dim_address" />
        <ContextCard.Strip tone="error">
          Incident · Assigned · Severity 3 · Aaron Johnson
        </ContextCard.Strip>
      </ContextCard>
    );
    const frame = screen.getByTestId('context-card-frame');
    const strip = screen.getByTestId('context-card-strip');

    expect(strip).toHaveTextContent(
      'Incident · Assigned · Severity 3 · Aaron Johnson'
    );
    expect(screen.getByTestId('context-card')).not.toContainElement(strip);
    expect(frame).toContainElement(strip);
    expect(frame).toHaveClass('tw:bg-utility-error-100');
    expect(frame).toHaveAttribute('data-strip', 'error');
  });

  it.each<[ContextCardTone, string]>([
    ['warning', 'tw:bg-utility-warning-100'],
    ['success', 'tw:bg-utility-success-100'],
  ])('tints the frame for the %s tone', (tone, frameClass) => {
    render(
      <ContextCard family="data">
        <ContextCard.Strip tone={tone}>Note</ContextCard.Strip>
      </ContextCard>
    );

    expect(screen.getByTestId('context-card-frame')).toHaveClass(frameClass);
  });

  it('leaves the frame untinted when there is no strip, and after it goes', () => {
    const { rerender } = render(
      <ContextCard family="data">
        <ContextCard.Strip>Incident</ContextCard.Strip>
      </ContextCard>
    );

    rerender(<ContextCard family="data" />);

    const frame = screen.getByTestId('context-card-frame');

    expect(screen.queryByTestId('context-card-strip')).toBeNull();
    expect(frame).not.toHaveAttribute('data-strip');
    expect(frame.className).not.toMatch(/bg-utility-(error|warning|success)/);
  });
});

describe('ContextCard.Tone', () => {
  it('tints the wash and icon tile once a slot sets the tone', () => {
    render(
      <ContextCard family="quality">
        <ContextCard.Tone tone="error" />
        <ContextCard.Header icon={Table} title="zip_in_range" />
      </ContextCard>
    );
    const card = screen.getByTestId('context-card');

    expect(card).toHaveAttribute('data-tone', 'error');
    expect(card.className).toContain('var(--tw-color-utility-error-50)_0');
    expect(screen.getByTestId('context-card-icon-tile')).toHaveClass(
      'tw:bg-utility-error-100'
    );
  });

  it("gives way to the card's own tone prop", () => {
    render(
      <ContextCard family="quality" tone="success">
        <ContextCard.Tone tone="error" />
      </ContextCard>
    );

    expect(screen.getByTestId('context-card')).toHaveAttribute(
      'data-tone',
      'success'
    );
  });

  it('returns to the family wash when the slot goes', () => {
    const { rerender } = render(
      <ContextCard family="quality">
        <ContextCard.Tone tone="warning" />
      </ContextCard>
    );

    rerender(<ContextCard family="quality" />);
    const card = screen.getByTestId('context-card');

    expect(card).not.toHaveAttribute('data-tone');
    expect(card.className).toContain('var(--tw-color-utility-indigo-50)_0');
  });
});

describe('ContextCard is static', () => {
  beforeEach(() => {
    // As the app registers them: every owner gets a profile link and its own
    // hover card everywhere else.
    setOwnerHrefResolver((owner) => `/users/${owner.name}`);
    setOwnerRenderer((owner, chip) => (
      <span data-testid={`owner-hover-card-${owner.id}`}>{chip}</span>
    ));
  });

  afterEach(() => {
    setOwnerHrefResolver(undefined);
    setOwnerRenderer(undefined);
  });

  const interactiveElements = () =>
    Array.from(
      screen
        .getByTestId('context-card')
        .querySelectorAll('a, button, [tabindex]:not([tabindex="-1"])')
    ).map((element) => element.getAttribute('data-testid'));

  it.each([
    [1, ['/users/user0']],
    [6, ['/users/user0', '/users/user1', '/users/user2']],
  ])(
    'with %i owner(s), owners link to their profiles but carry no hover card or +N list',
    (count, hrefs) => {
      render(
        <ContextCard family="data">
          <ContextCard.Rows rows={[ownerRow(count)]} />
        </ContextCard>
      );

      expect(screen.queryByTestId(/^owner-hover-card-/)).toBeNull();
      expect(interactiveElements()).toEqual(hrefs.map(() => 'owner-link'));
      expect(
        screen
          .getAllByTestId('owner-link')
          .map((link) => link.getAttribute('href'))
      ).toEqual(hrefs);
    }
  );

  it('a static people row names its owners without linking them', () => {
    render(
      <ContextCard family="data">
        <ContextCard.Rows rows={[{ ...ownerRow(2), isStatic: true }]} />
      </ContextCard>
    );

    expect(screen.queryAllByRole('link')).toHaveLength(0);
    expect(screen.queryByTestId(/^owner-hover-card-/)).toBeNull();
  });

  it('turns off the pointer for everything but its own controls and links', () => {
    mockClamped(true);
    render(
      <ContextCard family="data">
        <ContextCard.Pager page={1} total={2} onPageChange={vi.fn()} />
        <ContextCard.Description text="Long text" viewMoreHref="/table/t" />
      </ContextCard>
    );

    // Real pointer behaviour is checked in a browser (the app's
    // EntityPopOverCard browser test); here, the rule and its exemptions.
    const { className } = screen.getByTestId('context-card');

    expect(className).toContain(
      'tw:[&_*:not([data-card-control],a[href])]:pointer-events-none'
    );
    // pointer-events is inherited: without this the controls and links take
    // `none` from their parent and cannot be clicked.
    expect(className).toContain(
      'tw:[&_:is([data-card-control],a[href])]:pointer-events-auto'
    );
    expect(
      Array.from(document.querySelectorAll('[data-card-control]')).map(
        (control) => control.getAttribute('data-testid')
      )
    ).toEqual([
      'context-card-pager-previous',
      'context-card-pager-next',
      'context-card-view-more',
    ]);
  });

  it('leaves View more, the pager and the links as its only controls', () => {
    mockClamped(true);
    render(
      <ContextCard family="quality" tone="error">
        <ContextCard.Pager page={1} total={2} onPageChange={vi.fn()} />
        <ContextCard.Header
          icon={Table}
          path={['a', 'b', 'c', 'd', 'e']}
          title={'a_very_long_title_'.repeat(6)}
          typeLabel="Table"
        />
        <ContextCard.Description text="Long text" viewMoreHref="/table/t" />
        <ContextCard.Pills
          pills={[
            { label: 'Rows', value: 1_250_000 },
            { label: 'Prefix', value: 's3://company-lake-prod/raw/events/' },
            { label: 'Last run', unavailableReason: 'Request failed' },
          ]}
        />
        <ContextCard.Rows
          rows={[
            ownerRow(6),
            {
              kind: 'chips',
              id: 'tags',
              label: 'Tags',
              chips: chips(['A', 'B', 'C', 'D']),
            },
          ]}
        />
      </ContextCard>
    );

    expect(interactiveElements()).toEqual([
      'context-card-pager-previous',
      'context-card-pager-next',
      'context-card-view-more',
      'owner-link',
      'owner-link',
      'owner-link',
    ]);
  });
});

describe('ContextCard edge cases', () => {
  const tableCard = (children: ReactNode) =>
    render(
      <ContextCard family="data">
        <ContextCard.Header
          icon={Table}
          path={['sample_data', 'ecommerce_db', 'shopify']}
          title="dim_address_clean"
        />
        {children}
      </ContextCard>
    );

  it('long description: clamped to 2 lines with View more', () => {
    mockClamped(true);
    tableCard(
      <ContextCard.Description
        text={'Cleaned address dimension with one row per customer shipping address. '.repeat(
          4
        )}
        viewMoreHref="/table/dim_address_clean"
      />
    );

    expect(screen.getByTestId('context-card-description')).toHaveClass(
      'tw:line-clamp-2'
    );
    expect(screen.getByTestId('context-card-view-more')).toBeInTheDocument();
  });

  it('no description: the section is removed, no placeholder', () => {
    tableCard(<ContextCard.Description text={'  \n<p></p>\n'} />);

    expect(screen.queryByTestId('context-card-description')).toBeNull();
    expect(screen.queryByTestId('context-card-view-more')).toBeNull();
  });

  it('long title: one line, ellipsis, full name on hover', () => {
    render(
      <ContextCard family="data">
        <ContextCard.Header
          icon={Table}
          title={'fact_customer_lifetime_value_'.repeat(3)}
        />
      </ContextCard>
    );

    expect(screen.getByTestId('context-card-title')).toHaveClass('tw:truncate');
  });

  it('deep path: first and last two segments with … between', () => {
    render(
      <ContextCard family="data">
        <ContextCard.Header
          icon={Table}
          path={[
            'snowflake_prod',
            'ecommerce_db',
            'shopify',
            'dim_address_clean',
            'address',
          ]}
          title="postal_code"
        />
      </ContextCard>
    );
    const collapsed = screen.getByTestId('context-card-path-collapsed');
    const shown = Array.from(
      screen.getByTestId('context-card-path').querySelectorAll('.tw\\:max-w-30')
    ).map((segment) => segment.textContent);

    expect(shown).toEqual(['snowflake_prod', 'dim_address_clean', 'address']);
    expect(collapsed.querySelector('[aria-hidden]')).toHaveTextContent('…');
    // No tooltip: the full path is there for screen readers only.
    expect(collapsed.querySelector('.tw\\:sr-only')).toHaveTextContent(
      'snowflake_prod / ecommerce_db / shopify / dim_address_clean / address'
    );
    expect(collapsed.closest('button')).toBeNull();
  });

  it('no owner: the owner row stays with a dash', () => {
    tableCard(<ContextCard.Rows rows={[ownerRow(0)]} />);

    expect(screen.getByTestId('context-card-row-owner')).toHaveTextContent(
      '--'
    );
  });

  it('many owners: three avatars then +N', () => {
    tableCard(<ContextCard.Rows rows={[ownerRow(6)]} />);

    expect(screen.getByTestId('context-card-row-owner')).toHaveTextContent(
      '+3'
    );
  });

  it('many tags: two chips then +N', () => {
    tableCard(
      <ContextCard.Rows
        rows={[
          ownerRow(1),
          {
            kind: 'chips',
            id: 'tags',
            label: 'Tags',
            chips: chips([
              'PII.Sensitive',
              'Tier.Tier1',
              'Customer',
              'Finance',
              'Marketing',
            ]),
          },
        ]}
      />
    );

    expect(screen.getByTestId('context-card-chips-more')).toHaveTextContent(
      '+3'
    );
  });

  it('long pill value: capped at 200 px with an ellipsis', () => {
    tableCard(
      <ContextCard.Pills
        pills={[
          {
            label: 'Prefix',
            value: 's3://company-lake-prod/raw/events/clickstream/2026/',
          },
        ]}
      />
    );

    expect(screen.getByTestId('context-card-pill')).toHaveClass('tw:max-w-50');
    expect(pillValue('Prefix')).toHaveClass('tw:truncate');
  });

  it('loading: payload facts show at once, slower facts show a skeleton', () => {
    tableCard(
      <ContextCard.Pills
        pills={[
          { label: 'Rows', value: 14200 },
          { label: 'Tests', isLoading: true },
          { label: 'Last run', isLoading: true },
        ]}
      />
    );

    expect(screen.getAllByTestId('context-card-pill')).toHaveLength(1);
    expect(screen.getAllByTestId('context-card-pill-skeleton')).toHaveLength(2);
    expect(screen.getByTestId('context-card-pills')).toHaveAttribute(
      'aria-busy',
      'true'
    );
  });

  it('unavailable: a failed fact shows --, never 0, with the reason for screen readers', () => {
    tableCard(
      <ContextCard.Pills
        pills={[
          {
            label: 'Rows',
            value: 0,
            unavailableReason: 'Profiler request failed',
          },
          {
            label: 'Last profiled',
            unavailableReason: 'Profiler request failed',
          },
        ]}
      />
    );

    expect(pillValue('Rows')).toHaveTextContent('--');
    expect(pillValue('Rows')).not.toHaveTextContent('0');
    expect(pillValue('Last profiled')).toHaveTextContent('--');
    expect(pillValue('Rows').closest('button')).toBeNull();
    expect(pillValue('Rows').querySelector('.tw\\:sr-only')).toHaveTextContent(
      'Profiler request failed'
    );
  });

  it('no access: name, type and path, then the no-access message', () => {
    render(
      <ContextCard family="service">
        <ContextCard.Header
          icon={Table}
          path={['hr_db']}
          title="payroll_2026"
          typeLabel="Table"
        />
        <ContextCard.NoAccess />
      </ContextCard>
    );

    expect(screen.getByText('payroll_2026')).toBeInTheDocument();
    expect(screen.getByRole('img', { name: 'Table' })).toBeInTheDocument();
    expect(screen.getByText('hr_db')).toBeInTheDocument();
    expect(screen.getByTestId('context-card-no-access')).toHaveTextContent(
      'message.no-access-to-asset'
    );
    // A note on the core Card, one step off the card surface, with no
    // role="alert" that would announce on every hover.
    expect(screen.getByTestId('context-card-no-access')).toHaveClass(
      'tw:bg-secondary'
    );
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('deleted: red Deleted status with its time', () => {
    vi.useFakeTimers({ toFake: ['Date'] });
    vi.setSystemTime(NOW);
    const time = new Date(NOW.getTime() - 3 * DAY);
    render(
      <ContextCard family="data">
        <ContextCard.Status status="deleted" time={time} />
        <ContextCard.Header icon={Table} title="legacy_orders_sync" />
      </ContextCard>
    );

    expect(screen.getByText('label.deleted')).toHaveClass(
      'tw:text-error-primary'
    );
    expect(screen.getByTestId('context-card-status-dot')).toHaveAttribute(
      'data-status',
      'deleted'
    );
    expect(screen.getByText(relative(-3, 'day'))).toBeInTheDocument();
  });

  it('minimal entity: only name, type and path', () => {
    render(
      <ContextCard family="service">
        <ContextCard.Status label={undefined} status="gray" />
        <ContextCard.Header
          icon={Table}
          path={['sample_data', 'ecommerce_db']}
          title="scratch"
        />
        <ContextCard.Description text="" />
        <ContextCard.Pills pills={[{ label: 'Rows', value: null }]} />
        <ContextCard.Visual />
        <ContextCard.Rows
          rows={[
            { kind: 'people', id: 'experts', label: 'Experts', people: [] },
          ]}
        />
      </ContextCard>
    );

    expect(screen.getByText('scratch')).toBeInTheDocument();
    expect(screen.queryByTestId('context-card-description')).toBeNull();
    expect(screen.queryByTestId('context-card-pills')).toBeNull();
    expect(screen.queryByTestId('context-card-visual')).toBeNull();
    expect(screen.queryByTestId('context-card-rows')).toBeNull();
  });

  it('several results: the pager takes the status line and switches the face', () => {
    const faces = ['zip_in_range', 'zip_format_valid'];
    const Several = () => {
      const [page, setPage] = useState(1);

      return (
        <ContextCard family="quality" tone="error">
          <ContextCard.Pager
            label="2 failing tests"
            page={page}
            total={faces.length}
            onPageChange={setPage}
          />
          <ContextCard.Header icon={Table} title={faces[page - 1]} />
        </ContextCard>
      );
    };
    render(<Several />);

    expect(screen.queryByTestId('context-card-status')).toBeNull();
    expect(screen.getByText('zip_in_range')).toBeInTheDocument();

    fireEvent.click(screen.getByTestId('context-card-pager-next'));

    expect(screen.getByText('zip_format_valid')).toBeInTheDocument();
    expect(screen.getByTestId('context-card-pager-position')).toHaveTextContent(
      '2 / 2'
    );
    expect(screen.getByTestId('context-card-pager-next')).toBeDisabled();
  });
});
