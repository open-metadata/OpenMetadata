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

import { render, screen, within } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { Table, TableCard } from './table';

const ROWS = [
  { id: 'r1', name: 'alpha' },
  { id: 'r2', name: 'bravo' },
];

const renderTable = (props: Partial<Parameters<typeof Table>[0]> = {}) =>
  render(
    <Table aria-label="test-table" {...props}>
      <Table.Header>
        <Table.Head isRowHeader id="name">
          Name
        </Table.Head>
      </Table.Header>
      <Table.Body>
        {ROWS.map((row) => (
          <Table.Row id={row.id} key={row.id}>
            <Table.Cell>{row.name}</Table.Cell>
          </Table.Row>
        ))}
      </Table.Body>
    </Table>
  );

const firstCell = () =>
  screen.getAllByRole('row')[1].querySelector('td, th') as HTMLElement;

const renderLabelledHead = (wrapLabel?: boolean) =>
  render(
    <Table aria-label="label-table">
      <Table.Header>
        <Table.Head isRowHeader id="name" label="Name" wrapLabel={wrapLabel} />
      </Table.Header>
      <Table.Body>
        <Table.Row id="r1">
          <Table.Cell>alpha</Table.Cell>
        </Table.Row>
      </Table.Body>
    </Table>
  );

describe('Table.Head wrapLabel', () => {
  it('keeps the label on one line by default', () => {
    renderLabelledHead();

    expect(screen.getByText('Name')).toHaveClass('tw:whitespace-nowrap');
  });

  // A width-capped column must wrap its header, or it spills into the next one.
  it('wraps the label and lets its wrappers shrink when wrapLabel is set', () => {
    renderLabelledHead(true);

    const label = screen.getByText('Name');

    expect(label).not.toHaveClass('tw:whitespace-nowrap');
    expect(label).toHaveClass('tw:whitespace-normal', 'tw:wrap-anywhere');
    expect(label.parentElement).toHaveClass('tw:min-w-0');
    expect(label.parentElement?.parentElement).toHaveClass('tw:min-w-0');
  });
});

describe('Table header accessibility', () => {
  it('names the columnheader from its title content', () => {
    renderTable();

    // The header content wrapper must stay a plain div: a role="group"
    // wrapper makes Chromium compute an empty accessible name for the
    // columnheader, breaking getByRole('columnheader', { name }).
    expect(
      screen.getByRole('columnheader', { name: 'Name' })
    ).toBeInTheDocument();
    expect(
      screen
        .getByRole('columnheader', { name: 'Name' })
        .querySelector('[role="group"]')
    ).toBeNull();
  });
});

describe('Table header alignment', () => {
  it('starts header content by default and centres it on request', () => {
    render(
      <Table aria-label="aligned-table">
        <Table.Header>
          <Table.Head isRowHeader id="name">
            Name
          </Table.Head>
          <Table.Head align="center" id="allowed">
            Allowed
          </Table.Head>
        </Table.Header>
        <Table.Body>
          <Table.Row id="r1">
            <Table.Cell>alpha</Table.Cell>
            <Table.Cell>yes</Table.Cell>
          </Table.Row>
        </Table.Body>
      </Table>
    );

    const content = (name: string) =>
      screen.getByRole('columnheader', { name }).firstElementChild;

    expect(content('Name')).not.toHaveClass('tw:justify-center');
    expect(content('Allowed')).toHaveClass('tw:justify-center');
  });
});

describe('Table sizes', () => {
  it('applies the compact scale', () => {
    renderTable({ size: 'compact' });

    expect(screen.getAllByRole('row')[1]).toHaveClass('tw:h-10');
    expect(firstCell()).toHaveClass('tw:px-4', 'tw:py-2');
  });

  it('keeps sm and md unchanged', () => {
    const { unmount } = renderTable({ size: 'sm' });

    expect(screen.getAllByRole('row')[1]).toHaveClass('tw:h-14');
    unmount();

    renderTable({ size: 'md' });

    expect(screen.getAllByRole('row')[1]).toHaveClass('tw:h-18');
  });

  it('defaults to md when no size is given', () => {
    renderTable();

    expect(screen.getAllByRole('row')[1]).toHaveClass('tw:h-18');
  });
});

describe('Table variant', () => {
  const container = () => screen.getByRole('grid').parentElement;

  it('leaves the container unframed by default', () => {
    renderTable();

    expect(container()).not.toHaveClass('tw:bg-primary_alt');
  });

  it('frames the container on the muted step with a single-layer hover', () => {
    renderTable({ variant: 'muted' });

    expect(container()).toHaveClass(
      'tw:bg-primary_alt',
      'tw:dark:border-primary',
      'tw:[&_tbody:not(table_table_tbody):not([data-empty])>tr:not([data-no-hover]):hover>td]:bg-primary_hover'
    );
  });

  it('marks only an empty body with the data-empty hook the hover rules skip', () => {
    const { container: populated } = renderTable();
    const { container: empty } = render(
      <Table aria-label="empty-table">
        <Table.Header>
          <Table.Head isRowHeader id="name">
            Name
          </Table.Head>
        </Table.Header>
        <Table.Body renderEmptyState={() => 'nothing here'}>{[]}</Table.Body>
      </Table>
    );

    expect(populated.querySelector('tbody')).not.toHaveAttribute('data-empty');
    expect(empty.querySelector('tbody')).toHaveAttribute('data-empty');
  });
});

describe('Table highlightRowOnHover', () => {
  const bodyRow = () => screen.getAllByRole('row')[1];

  it('tints a row on hover by default', () => {
    renderTable();

    expect(bodyRow()).toHaveClass('tw:[&:hover]:bg-secondary');
    expect(bodyRow()).not.toHaveAttribute('data-no-hover');
  });

  // A read-only table has no row action, so a hover tint promises a click
  // that does nothing.
  it('drops the row hover and opts out of the muted hover when false', () => {
    renderTable({ highlightRowOnHover: false, variant: 'muted' });

    expect(bodyRow()).not.toHaveClass('tw:[&:hover]:bg-secondary');
    expect(bodyRow().className).not.toContain(':hover]');
    expect(bodyRow()).toHaveAttribute('data-no-hover');
  });
});

describe('Table selection', () => {
  it('renders a checkbox per row and a select-all for multiple selection', () => {
    renderTable({ selectionBehavior: 'toggle', selectionMode: 'multiple' });

    expect(screen.getAllByRole('checkbox')).toHaveLength(ROWS.length + 1);
  });

  it('renders no select-all control for single selection', () => {
    renderTable({ selectionBehavior: 'toggle', selectionMode: 'single' });

    expect(document.querySelector('thead input[type="checkbox"]')).toBeNull();
  });

  it('names the single-selection control so it does not just announce "checkbox"', () => {
    renderTable({ selectionBehavior: 'toggle', selectionMode: 'single' });

    // React Aria's selection slot only accepts a checkbox, so the control looks
    // like a radio but announces as a checkbox. The label carries the "one row"
    // affordance the role cannot.
    const labels = screen
      .getAllByRole('checkbox')
      .map((box) => box.getAttribute('aria-label'));

    expect(labels).toEqual(ROWS.map(() => 'Select one row'));
  });

  it('selects one row at a time in single-selection mode', async () => {
    renderTable({ selectionBehavior: 'toggle', selectionMode: 'single' });
    const rows = screen.getAllByRole('row').slice(1);
    const controlFor = (row: HTMLElement) =>
      within(row).getByRole('checkbox') as HTMLInputElement;

    controlFor(rows[0]).click();

    expect(rows[0]).toHaveAttribute('data-selected');

    controlFor(rows[1]).click();

    expect(rows[0]).not.toHaveAttribute('data-selected');
    expect(rows[1]).toHaveAttribute('data-selected');
  });
});

describe('Table', () => {
  it('can omit the selection cell for a full-width synthetic row', () => {
    render(
      <Table
        aria-label="Metrics"
        selectionBehavior="toggle"
        selectionMode="multiple">
        <Table.Header>
          <Table.Head id="metric" label="Metric" />
          <Table.Head id="description" label="Description" />
        </Table.Header>
        <Table.Body>
          <Table.Row id="metric-row">
            <Table.Cell>Gross margin</Table.Cell>
            <Table.Cell>Margin after costs</Table.Cell>
          </Table.Row>
          <Table.Row hideSelectionCell id="group-row">
            <Table.Cell colSpan={3}>Profitability</Table.Cell>
          </Table.Row>
        </Table.Body>
      </Table>
    );

    const metricRow = screen.getByText('Gross margin').closest('tr');
    const groupRow = screen.getByText('Profitability').closest('tr');

    expect(metricRow).not.toBeNull();
    expect(groupRow).not.toBeNull();
    expect(
      within(metricRow as HTMLElement).getByRole('checkbox')
    ).toBeVisible();
    expect(
      within(groupRow as HTMLElement).queryByRole('checkbox')
    ).not.toBeInTheDocument();
    expect(screen.getByText('Profitability').closest('td')).toHaveAttribute(
      'colspan',
      '3'
    );
  });

  it('can omit the selection cell for a full-width synthetic row in single-selection mode', () => {
    // The same gate (`selectionBehavior === 'toggle'`) drives the selection
    // cell for both selection modes, so a `hideSelectionCell` synthetic row
    // must not crash under single selection either.
    render(
      <Table
        aria-label="Metrics"
        selectionBehavior="toggle"
        selectionMode="single">
        <Table.Header>
          <Table.Head id="metric" label="Metric" />
          <Table.Head id="description" label="Description" />
        </Table.Header>
        <Table.Body>
          <Table.Row id="metric-row">
            <Table.Cell>Gross margin</Table.Cell>
            <Table.Cell>Margin after costs</Table.Cell>
          </Table.Row>
          <Table.Row hideSelectionCell id="group-row">
            <Table.Cell colSpan={3}>Profitability</Table.Cell>
          </Table.Row>
        </Table.Body>
      </Table>
    );

    const metricRow = screen.getByText('Gross margin').closest('tr');
    const groupRow = screen.getByText('Profitability').closest('tr');

    expect(metricRow).not.toBeNull();
    expect(groupRow).not.toBeNull();
    // A normal row still gets its single-selection control: the gate must
    // hide the cell only for the `hideSelectionCell` row, not every row.
    expect(
      within(metricRow as HTMLElement).getByRole('checkbox')
    ).toBeVisible();
    // The synthetic row must not emit a selection cell — react-aria otherwise
    // throws "Cell count must match column count" at render.
    expect(
      within(groupRow as HTMLElement).queryByRole('checkbox')
    ).not.toBeInTheDocument();
    expect(screen.getByText('Profitability').closest('td')).toHaveAttribute(
      'colspan',
      '3'
    );
  });
});

describe('TableCard theme roles', () => {
  it('uses shared surface and subtle-border roles', () => {
    const { container } = render(
      <TableCard.Root data-testid="table-card">
        <TableCard.Header title="Assets" />
      </TableCard.Root>
    );
    const header = container.firstElementChild?.firstElementChild;

    expect(screen.getByTestId('table-card')).toHaveClass(
      'tw:bg-surface',
      'tw:after:outline-subtle'
    );
    // Drawn inside the card: an outer outline is clipped by any scrolling
    // parent the card sits flush against (e.g. the top of a modal body).
    expect(screen.getByTestId('table-card')).toHaveClass(
      'tw:after:-outline-offset-1'
    );
    // On an overlay above the content, inside the card's own stacking
    // context: an outline on the card itself is painted over by a sticky
    // (z-10, opaque) table header.
    expect(screen.getByTestId('table-card')).toHaveClass(
      'tw:isolate',
      'tw:after:absolute',
      'tw:after:z-20'
    );
    expect(header).toHaveClass('tw:bg-surface', 'tw:border-subtle');
  });

  it('muted variant sits on primary_alt with a visible edge and row hover', () => {
    render(<TableCard.Root data-testid="table-card" variant="muted" />);
    const card = screen.getByTestId('table-card');

    expect(card).toHaveClass(
      'tw:bg-primary_alt',
      'tw:after:outline-secondary',
      'tw:dark:after:outline-primary',
      'tw:dark:[&_table:not(table_table)]:bg-primary_alt',
      'tw:[&_tbody:not(table_table_tbody):not([data-empty])>tr:not([data-no-hover]):hover>td]:bg-primary_hover',
      // Clamped markdown must fade into the muted row, not the surface.
      'tw:dark:[&_tbody:not(table_table_tbody)]:[--markdown-clamp-fade-color:var(--tw-color-bg-secondary)]!'
    );
    expect(card).not.toHaveClass('tw:bg-surface');
    expect(card).not.toHaveClass('tw:after:outline-subtle');
  });
});
