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
import {
  act,
  cleanup,
  fireEvent,
  render,
  screen,
  waitFor,
  within,
} from '@testing-library/react';
import { CheckboxContext } from 'react-aria-components';
import { useState } from 'react';
import { describe, expect, it, vi } from 'vitest';
import { FilterSelect } from './filter-select';
import { DropdownStagedFooter } from './filter-select.shared';
import type { FilterSelectProps } from './filter-select.types';

// The test env registers no i18n backend, so resolve the keys this component
// renders to their en-us texts; everything else falls through as the raw key.
const EN_LABELS: Record<string, string> = {
  'label.apply': 'Apply',
  'label.apply-count': 'Apply ({{count}})',
  'label.cancel': 'Cancel',
  'label.clear': 'Clear',
  'label.clear-all': 'Clear all',
  'label.count-selected': '{{count}} selected',
  'label.loading': 'Loading…',
  'label.no-data-found': 'No data found',
  'label.none-selected': 'None selected',
  'label.remove-filter': 'Remove filter',
  'label.search': 'Search',
  'label.select-all': 'Select all',
};

vi.mock('react-i18next', () => ({
  useTranslation: () => ({
    t: (key: string, options?: Record<string, unknown>) => {
      const text = EN_LABELS[key] ?? key;

      return Object.entries(options ?? {}).reduce(
        (resolved, [name, value]) =>
          resolved.replace(`{{${name}}}`, String(value)),
        text
      );
    },
  }),
}));

const OPTIONS = [
  { value: 'snowflake', label: 'Snowflake', count: 12 },
  { value: 'bigquery', label: 'BigQuery', count: 8 },
  { value: 'redshift', label: 'Redshift', count: 3 },
];

const renderFilter = (props: Partial<FilterSelectProps> = {}) => {
  const onChange = vi.fn();

  render(
    <FilterSelect
      isOpen
      label="Service"
      options={OPTIONS}
      selectedValues={[]}
      onChange={onChange}
      {...props}
    />
  );

  return { onChange };
};

// react-aria fires onSelectionChange('all') for ⌘/Ctrl+A on a focused menu
// row; drive the same native keydown the browser would.
const selectAllByKeyboard = (focusRow = 'snowflake') => {
  const menu = screen.getByRole('menu');
  screen.getByTestId(focusRow).focus();

  act(() =>
    menu.dispatchEvent(
      new KeyboardEvent('keydown', {
        key: 'a',
        ctrlKey: true,
        bubbles: true,
        cancelable: true,
      })
    )
  );
};

describe('FilterSelect', () => {
  it('renders one row per option with its count', () => {
    renderFilter();

    expect(screen.getAllByRole('menuitemcheckbox')).toHaveLength(3);
    expect(screen.getByText('Snowflake')).toBeInTheDocument();
    expect(screen.getByText('12')).toBeInTheDocument();
  });

  it('hides counts when hideCounts is set', () => {
    renderFilter({ hideCounts: true });

    expect(screen.queryByText('12')).not.toBeInTheDocument();
  });

  it('applies a toggle immediately in immediate mode', () => {
    const { onChange } = renderFilter();

    fireEvent.click(screen.getByText('Snowflake'));

    expect(onChange).toHaveBeenCalledWith(['snowflake']);
  });

  it('keeps values selected under another search when toggling (staged)', () => {
    const { onChange } = renderFilter({
      commitMode: 'staged',
      selectedValues: ['redshift'],
    });

    fireEvent.click(screen.getByText('Snowflake'));

    expect(onChange).not.toHaveBeenCalled();

    fireEvent.click(screen.getByTestId('update-btn'));

    expect(onChange).toHaveBeenCalledWith(
      expect.arrayContaining(['redshift', 'snowflake'])
    );
  });

  it('bolds the trigger label only while its menu is open', () => {
    const props = {
      label: 'Service',
      options: OPTIONS,
      triggerVariant: 'button' as const,
      onChange: vi.fn(),
    };
    const { rerender } = render(
      <FilterSelect {...props} isOpen={false} selectedValues={[]} />
    );
    const text = screen.getByTestId('search-dropdown-Service');

    expect(text).not.toHaveClass('tw:font-bold');
    // The reserved bold width comes from the label itself, so the row doesn't shift on open.
    expect(text).toHaveAttribute('data-label', 'Service');

    rerender(<FilterSelect {...props} isOpen selectedValues={[]} />);

    expect(screen.getByTestId('search-dropdown-Service')).toHaveClass(
      'tw:font-bold'
    );
  });

  it('resyncs staged selections on a controlled programmatic open', () => {
    const onChange = vi.fn();
    const props = {
      commitMode: 'staged' as const,
      label: 'Service',
      options: OPTIONS,
      onChange,
    };
    const { rerender } = render(
      <FilterSelect {...props} isOpen={false} selectedValues={['redshift']} />
    );

    rerender(<FilterSelect {...props} isOpen selectedValues={['snowflake']} />);
    fireEvent.click(screen.getByTestId('update-btn'));

    expect(onChange).toHaveBeenCalledWith(['snowflake']);
  });

  it('keeps a staged click when selectedValues is re-derived while open', () => {
    // Consumers pass `selectedValues` as a memo over server-fetched options, so
    // a late suggestions response hands over a new array holding the same
    // values. Re-syncing on that would discard the row just clicked.
    const onChange = vi.fn();
    const props = {
      commitMode: 'staged' as const,
      isOpen: true,
      label: 'Service',
      options: OPTIONS,
      onChange,
    };
    const { rerender } = render(
      <FilterSelect {...props} selectedValues={['redshift']} />
    );

    fireEvent.click(screen.getByText('Snowflake'));

    // The late fetch resolves: same values, brand new array identity.
    rerender(<FilterSelect {...props} selectedValues={['redshift']} />);
    fireEvent.click(screen.getByTestId('update-btn'));

    expect(onChange).toHaveBeenCalledWith(
      expect.arrayContaining(['redshift', 'snowflake'])
    );
  });

  it('applies an external selectedValues change that arrives while open', () => {
    // Explore quick filters stay mounted and open across query-string-only
    // navigation, so a filter cleared that way must reach the staged set —
    // otherwise Apply writes the stale value back.
    const onChange = vi.fn();
    const props = {
      commitMode: 'staged' as const,
      isOpen: true,
      label: 'Service',
      options: OPTIONS,
      onChange,
    };
    const { rerender } = render(
      <FilterSelect {...props} selectedValues={['redshift']} />
    );

    rerender(<FilterSelect {...props} selectedValues={[]} />);
    fireEvent.click(screen.getByTestId('update-btn'));

    expect(onChange).toHaveBeenCalledWith([]);
  });

  it('does not commit staged toggles on cancel', () => {
    const { onChange } = renderFilter({ commitMode: 'staged' });

    fireEvent.click(screen.getByText('Snowflake'));
    fireEvent.click(screen.getByTestId('close-btn'));

    expect(onChange).not.toHaveBeenCalled();
  });

  it('renders the null option through the same row component', () => {
    renderFilter({
      nullOption: { value: 'OM_NULL_FIELD', label: 'No Service', count: 5 },
    });

    const rows = screen.getAllByRole('menuitemcheckbox');

    expect(rows).toHaveLength(4);
    expect(rows[0]).toHaveTextContent('No Service');
  });

  it('select all toggles every displayed value row, not the null option', () => {
    const { onChange } = renderFilter({
      showSelectAll: true,
      nullOption: { value: 'OM_NULL_FIELD', label: 'No Service' },
    });

    fireEvent.click(screen.getByLabelText('Select all'));

    expect(onChange).toHaveBeenCalledWith([
      'snowflake',
      'bigquery',
      'redshift',
    ]);
  });

  it('select all works inside a slotted checkbox context, like a table header', () => {
    const onChange = vi.fn();

    render(
      <CheckboxContext.Provider value={{ slots: { selection: {} } }}>
        <FilterSelect
          isOpen
          showSelectAll
          label="Service"
          options={OPTIONS}
          selectedValues={[]}
          onChange={onChange}
        />
      </CheckboxContext.Provider>
    );

    fireEvent.click(screen.getByLabelText('Select all'));

    expect(onChange).toHaveBeenCalledWith([
      'snowflake',
      'bigquery',
      'redshift',
    ]);
  });

  it('deselecting select all keeps selections hidden by the search', () => {
    const { onChange } = renderFilter({
      searchable: true,
      showSelectAll: true,
      selectedValues: ['snowflake', 'bigquery', 'redshift'],
    });

    fireEvent.change(screen.getByPlaceholderText('Search'), {
      target: { value: 'snow' },
    });
    fireEvent.click(screen.getByLabelText('Select all'));

    expect(onChange).toHaveBeenCalledWith(['bigquery', 'redshift']);
  });

  it('keyboard select-all (Ctrl+A) selects displayed rows, not the null option', () => {
    const { onChange } = renderFilter({
      showSelectAll: true,
      nullOption: { value: 'OM_NULL_FIELD', label: 'No Service' },
    });

    selectAllByKeyboard();

    expect(onChange).toHaveBeenCalledWith([
      'snowflake',
      'bigquery',
      'redshift',
    ]);
  });

  it('keyboard select-all and the checkbox select-all commit the same set', () => {
    const changes: string[][] = [];
    const Controlled = () => {
      const [selected, setSelected] = useState<string[]>([]);

      return (
        <FilterSelect
          isOpen
          showSelectAll
          label="Service"
          nullOption={{ value: 'OM_NULL_FIELD', label: 'No Service' }}
          options={OPTIONS}
          selectedValues={selected}
          onChange={(v) => {
            changes.push(v);
            setSelected(v);
          }}
        />
      );
    };
    render(<Controlled />);

    // ⌘A from a menu row excludes the null option, matching the checkbox.
    selectAllByKeyboard();
    expect(changes.at(-1)).toEqual(['snowflake', 'bigquery', 'redshift']);

    // Deselecting via the checkbox now clears every displayed row too — the
    // keyboard path no longer commits a wider set that strands the null.
    fireEvent.click(screen.getByLabelText('Select all'));
    expect(changes.at(-1)).toEqual([]);
  });

  it('keyboard select-all merges displayed rows with selections hidden by the search', () => {
    const changes: string[][] = [];
    const Controlled = () => {
      const [selected, setSelected] = useState<string[]>(['snowflake']);

      return (
        <FilterSelect
          isOpen
          searchable
          showSelectAll
          label="Service"
          nullOption={{ value: 'OM_NULL_FIELD', label: 'No Service' }}
          options={OPTIONS}
          selectedValues={selected}
          onChange={(v) => {
            changes.push(v);
            setSelected(v);
          }}
        />
      );
    };
    render(<Controlled />);

    fireEvent.change(screen.getByPlaceholderText('Search'), {
      target: { value: 'big' },
    });

    // 'bigquery' is the only displayed row; 'snowflake' is filtered out, so it
    // is retained via ...current, and the null (hidden by the search) is still
    // excluded — matching the checkbox scope.
    selectAllByKeyboard('bigquery');
    expect(changes.at(-1)).toEqual(['snowflake', 'bigquery']);
  });

  it('ignores keyboard select-all while the search box has focus', () => {
    const { onChange } = renderFilter({
      searchable: true,
      showSelectAll: true,
    });

    screen.getByPlaceholderText('Search').focus();
    act(() =>
      screen.getByRole('menu').dispatchEvent(
        new KeyboardEvent('keydown', {
          key: 'a',
          ctrlKey: true,
          bubbles: true,
          cancelable: true,
        })
      )
    );

    expect(onChange).not.toHaveBeenCalled();
  });

  it('filters locally when no onSearch is given', () => {
    renderFilter({ searchable: true });

    fireEvent.change(screen.getByPlaceholderText('Search'), {
      target: { value: 'big' },
    });

    expect(screen.getAllByRole('menuitemcheckbox')).toHaveLength(1);
    expect(screen.getByText('BigQuery')).toBeInTheDocument();
  });

  it('turns off browser autocomplete on the search box', () => {
    renderFilter({ searchable: true });

    expect(screen.getByPlaceholderText('Search')).toHaveAttribute(
      'autocomplete',
      'off'
    );
  });

  it('delegates filtering to onSearch when given', () => {
    const onSearch = vi.fn();
    renderFilter({ searchable: true, onSearch });

    fireEvent.change(screen.getByPlaceholderText('Search'), {
      target: { value: 'big' },
    });

    expect(onSearch).toHaveBeenCalledWith('big');
    expect(screen.getAllByRole('menuitemcheckbox')).toHaveLength(3);
  });

  it('surfaces a selected value missing from the options', () => {
    renderFilter({
      selectedValues: ['mysql'],
      resolveMissingLabel: (value) => value.toUpperCase(),
    });

    expect(screen.getByText('MYSQL')).toBeInTheDocument();
  });

  it('single select marks the chosen row like the sidebar selected item with no tick icon', () => {
    renderFilter({ selectionMode: 'single', selectedValues: ['snowflake'] });

    const row = screen.getByTestId('snowflake');

    // No check glyph any more: these options carry no icons, so the selected
    // row must contain no svg at all (the tick used to render one).
    expect(row.querySelector('svg')).toBeNull();
    expect(row.querySelector('div')?.className).toContain('bg-brand-primary');
    expect(
      screen.getByTitle('Snowflake').parentElement?.className ?? ''
    ).toContain('text-brand-secondary');
  });

  it('single select brands the icon and count pill of the chosen row', () => {
    const IconStub = (props: { className?: string }) => (
      <svg data-testid="opt-icon" {...props} />
    );
    renderFilter({
      selectionMode: 'single',
      selectedValues: ['snowflake'],
      options: [
        { value: 'snowflake', label: 'Snowflake', count: 1204, icon: IconStub },
        { value: 'bigquery', label: 'BigQuery', count: 867, icon: IconStub },
      ],
    });

    const selected = screen.getByTestId('snowflake');
    const other = screen.getByTestId('bigquery');

    // The row-level override recolors the option's svg on selection…
    expect(selected.className).toContain('[&_svg]:text-fg-brand-secondary_alt');
    expect(other.className).not.toContain('[&_svg]:text-fg-brand');
    // …and the count pill flips to the brand border and text.
    const selectedPill = within(selected).getByTestId('filter-count');
    const otherPill = within(other).getByTestId('filter-count');

    expect(selectedPill.className).toContain('border-utility-brand-200');
    expect(selectedPill.className).toContain('text-brand-secondary');
    expect(otherPill.className).toContain('border-secondary');
    expect(otherPill.className).not.toContain('text-brand-secondary');
  });

  it('single select applies the clicked value and reports one value', () => {
    const { onChange } = renderFilter({ selectionMode: 'single' });

    fireEvent.click(screen.getByText('BigQuery'));

    expect(onChange).toHaveBeenCalledWith(['bigquery']);
  });

  it('staged single select waits for Apply and keeps the popover open', () => {
    const onOpenChange = vi.fn();
    const { onChange } = renderFilter({
      commitMode: 'staged',
      onOpenChange,
      selectionMode: 'single',
    });

    fireEvent.click(screen.getByText('BigQuery'));

    expect(onChange).not.toHaveBeenCalled();
    expect(onOpenChange).not.toHaveBeenCalledWith(false);

    fireEvent.click(screen.getByTestId('update-btn'));

    expect(onChange).toHaveBeenCalledWith(['bigquery']);
  });

  it('staged single select replaces the staged pick instead of adding', () => {
    const { onChange } = renderFilter({
      commitMode: 'staged',
      selectionMode: 'single',
    });

    fireEvent.click(screen.getByText('BigQuery'));
    fireEvent.click(screen.getByText('Snowflake'));
    fireEvent.click(screen.getByTestId('update-btn'));

    expect(onChange).toHaveBeenCalledWith(['snowflake']);
  });

  it('shows the selection count in the trigger', () => {
    renderFilter({
      selectedValues: ['snowflake', 'bigquery'],
      'data-testid': 'service-filter',
    });

    expect(screen.getByTestId('service-filter')).toHaveTextContent('Service');
    expect(screen.getByTestId('filter-count-badge')).toHaveTextContent('2');
  });

  it('renders an already-rendered node icon and a helper text', () => {
    renderFilter({
      helperText: 'Pick values to refine',
      options: [
        {
          value: 'snowflake',
          label: 'Snowflake',
          icon: <img alt="" data-testid="node-icon" src="snowflake.svg" />,
        },
      ],
    });

    expect(screen.getByTestId('node-icon')).toBeInTheDocument();
    expect(screen.getByText('Pick values to refine')).toBeInTheDocument();
  });

  it('renders an array icon node without throwing', () => {
    renderFilter({
      options: [
        {
          value: 'snowflake',
          label: 'Snowflake',
          icon: [
            <img alt="" key="a" src="a.svg" />,
            <img alt="" key="b" src="b.svg" />,
          ],
        },
      ],
    });

    expect(screen.getByText('Snowflake')).toBeInTheDocument();
  });

  it('renders a borderless trigger by default and a bordered one on request', () => {
    const { rerender } = render(
      <FilterSelect
        data-testid="trigger-test"
        label="Service"
        options={OPTIONS}
        selectedValues={[]}
        triggerVariant="button"
        onChange={() => undefined}
      />
    );

    expect(screen.getByTestId('trigger-test').className).not.toContain(
      'shadow-xs-skeuomorphic'
    );

    rerender(
      <FilterSelect
        bordered
        data-testid="trigger-test"
        label="Service"
        options={OPTIONS}
        selectedValues={[]}
        triggerVariant="button"
        onChange={() => undefined}
      />
    );

    expect(screen.getByTestId('trigger-test').className).toContain(
      'shadow-xs-skeuomorphic'
    );
  });

  it('brands the button trigger once a value is selected', () => {
    const renderTrigger = (selectedValues: string[]) => (
      <FilterSelect
        bordered
        data-testid="trigger-test"
        label="Service"
        options={OPTIONS}
        selectedValues={selectedValues}
        triggerVariant="button"
        onChange={() => undefined}
      />
    );
    const { rerender } = render(renderTrigger(['snowflake']));
    const selected = screen.getByTestId('trigger-test').className;

    expect(selected).toContain('tw:text-fg-brand-primary');
    expect(selected).toContain('tw:after:outline-brand');
    expect(selected).toContain('tw:dark:after:outline-fg-brand-primary_alt');
    // The brand set replaces the Button's neutral colours rather than racing them.
    expect(selected).not.toContain('tw:text-secondary ');
    expect(selected).not.toContain('tw:after:outline-primary');
    // The chevron stays neutral; only the label and outline turn brand.
    expect(selected).not.toContain('data-icon:text-fg-brand-primary');

    rerender(renderTrigger([]));

    expect(screen.getByTestId('trigger-test').className).not.toContain(
      'text-fg-brand-primary'
    );
  });

  it('keeps the chip trigger chevron neutral when a value is selected', () => {
    render(
      <FilterSelect
        data-testid="chip-trigger"
        label="Service"
        options={OPTIONS}
        selectedValues={['snowflake']}
        onChange={() => undefined}
      />
    );
    const chevron = screen.getByTestId('chip-trigger').querySelector('svg');

    expect(chevron?.getAttribute('class')).toContain('tw:text-fg-quaternary');
    expect(chevron?.getAttribute('class')).not.toContain(
      'text-fg-brand-primary'
    );
  });

  it('sizes the input trigger on the Select scale', () => {
    const renderInput = (size?: 'sm' | 'md') => (
      <FilterSelect
        data-testid="input-trigger"
        label="Service"
        options={OPTIONS}
        selectedValues={[]}
        size={size}
        triggerVariant="input"
        onChange={() => undefined}
      />
    );
    const { rerender } = render(renderInput());

    expect(screen.getByTestId('input-trigger')).toHaveClass(
      'tw:px-3',
      'tw:py-2'
    );

    rerender(renderInput('md'));

    expect(screen.getByTestId('input-trigger')).toHaveClass(
      'tw:px-3.5',
      'tw:py-2.5'
    );
    expect(screen.getByTestId('input-trigger')).not.toHaveClass('tw:h-8');
  });

  it('exposes the label-keyed trigger test id as well as the key-keyed one', () => {
    // The component this replaces put a second test id on an element inside
    // the trigger, keyed by visible label rather than by filter key. A dozen
    // specs click filters that way ("search-dropdown-Data Products").
    renderFilter({ 'data-testid': 'search-dropdown-tier', label: 'Tier' });

    expect(screen.getByTestId('search-dropdown-tier')).toBeInTheDocument();
    expect(screen.getByTestId('search-dropdown-Tier')).toBeInTheDocument();
  });

  it('exposes the legacy dropdown test ids the E2E suite drives', () => {
    // The Playwright suite addresses filters through the ids the component
    // this replaced used. Renaming them silently breaks ~160 references across
    // 23 spec files, so the contract is pinned here rather than in the specs.
    renderFilter({
      searchable: true,
      commitMode: 'staged',
      nullOption: { value: 'OM_NULL_FIELD', label: 'No Service' },
    });

    expect(screen.getByTestId('drop-down-menu')).toBeInTheDocument();
    expect(screen.getByTestId('search-input')).toBeInTheDocument();
    // Each row carries the bare value id and its checked state as
    // aria-checked on the menu item itself.
    expect(screen.getByTestId('snowflake')).toBeInTheDocument();
    expect(screen.getByTestId('snowflake')).toHaveAttribute(
      'aria-checked',
      'false'
    );
    expect(screen.getByTestId('OM_NULL_FIELD')).toBeInTheDocument();
    expect(screen.getByTestId('update-btn')).toBeInTheDocument();
    expect(screen.getByTestId('close-btn')).toBeInTheDocument();
  });

  it('reflects the selection as aria-checked, radio role for single select', () => {
    renderFilter({ selectedValues: ['snowflake'] });

    expect(screen.getByTestId('snowflake')).toHaveAttribute(
      'aria-checked',
      'true'
    );
    expect(screen.getByTestId('bigquery')).toHaveAttribute(
      'aria-checked',
      'false'
    );

    cleanup();
    renderFilter({ selectionMode: 'single', selectedValues: ['snowflake'] });

    expect(
      screen.getByRole('menuitemradio', { name: /Snowflake/ })
    ).toHaveAttribute('aria-checked', 'true');
  });

  it('shows the empty state when nothing is displayed', () => {
    renderFilter({ options: [] });

    expect(screen.getByText('No data found')).toBeInTheDocument();
  });

  it('renders selected values as chips on the chips input trigger', () => {
    renderFilter({
      isOpen: false,
      selectedValues: ['snowflake', 'bigquery'],
      triggerDisplay: 'chips',
      triggerVariant: 'input',
    });

    const chips = screen.getAllByTestId('filter-chip');
    expect(chips).toHaveLength(2);
    expect(chips[0]).toHaveTextContent('Snowflake');
    expect(chips[1]).toHaveTextContent('BigQuery');
  });

  it('removing a chip reports the remaining values', () => {
    const { onChange } = renderFilter({
      isOpen: false,
      selectedValues: ['snowflake', 'bigquery'],
      triggerDisplay: 'chips',
      triggerVariant: 'input',
    });

    const [removeSnowflake] = screen.getAllByRole('button', {
      name: 'Remove filter',
    });
    fireEvent.click(removeSnowflake);

    expect(onChange).toHaveBeenCalledWith(['bigquery']);
  });

  it('clear all empties the staged selection without committing', () => {
    const { onChange } = renderFilter({
      commitMode: 'staged',
      selectedValues: ['snowflake', 'bigquery'],
    });

    fireEvent.click(screen.getByTestId('clear-filter-btn'));

    expect(onChange).not.toHaveBeenCalled();

    fireEvent.click(screen.getByTestId('update-btn'));

    expect(onChange).toHaveBeenCalledWith([]);
  });

  it('formats row counts with locale separators', () => {
    renderFilter({
      options: [{ value: 'snowflake', label: 'Snowflake', count: 1204 }],
    });

    expect(screen.getByText('1,204')).toBeInTheDocument();
  });

  it('regular typography drops the medium weight on the trigger', () => {
    render(
      <FilterSelect
        data-testid="trigger-regular"
        label="Service"
        options={OPTIONS}
        selectedValues={[]}
        triggerVariant="button"
        typography="regular"
        onChange={() => undefined}
      />
    );

    expect(screen.getByTestId('trigger-regular').className).toContain(
      'font-normal'
    );
  });

  it('apply carries the staged count, and drops it when nothing is staged', () => {
    renderFilter({ commitMode: 'staged', selectedValues: ['snowflake'] });

    expect(screen.getByTestId('update-btn')).toHaveTextContent('Apply (1)');

    fireEvent.click(screen.getByTestId('clear-filter-btn'));

    expect(screen.getByTestId('update-btn')).toHaveTextContent('Apply');
    expect(screen.getByTestId('update-btn')).not.toHaveTextContent('(');
  });

  it('staged clear all is disabled until something is staged', () => {
    renderFilter({ commitMode: 'staged' });

    expect(screen.getByTestId('clear-filter-btn')).toBeDisabled();

    fireEvent.click(screen.getByText('Snowflake'));

    expect(screen.getByTestId('clear-filter-btn')).toBeEnabled();

    fireEvent.click(screen.getByTestId('clear-filter-btn'));

    expect(screen.getByTestId('clear-filter-btn')).toBeDisabled();
  });

  it('drops the selection footer when the value is not clearable', () => {
    renderFilter({
      isClearable: false,
      selectedValues: ['snowflake'],
      selectionMode: 'single',
      showRadio: true,
    });

    expect(screen.queryByTestId('selected-count')).not.toBeInTheDocument();
    expect(screen.queryByTestId('clear-filter-btn')).not.toBeInTheDocument();
  });

  it('immediate mode footer reports the count and clears on demand', () => {
    const { onChange } = renderFilter({
      selectedValues: ['snowflake', 'bigquery'],
    });

    expect(screen.getByTestId('selected-count')).toHaveTextContent(
      '2 selected'
    );

    fireEvent.click(screen.getByTestId('clear-filter-btn'));

    expect(onChange).toHaveBeenCalledWith([]);
  });

  it('immediate mode footer reports an empty selection', () => {
    renderFilter();

    expect(screen.getByTestId('selected-count')).toHaveTextContent(
      'None selected'
    );
    expect(screen.getByTestId('clear-filter-btn')).toBeDisabled();
  });

  it('single select has no footer', () => {
    renderFilter({ selectionMode: 'single', selectedValues: ['snowflake'] });

    expect(screen.queryByTestId('selected-count')).not.toBeInTheDocument();
    expect(screen.queryByTestId('clear-filter-btn')).not.toBeInTheDocument();
  });

  it('staged mode keeps the Apply footer, not the status footer', () => {
    renderFilter({ commitMode: 'staged', selectedValues: ['snowflake'] });

    expect(screen.queryByTestId('selected-count')).not.toBeInTheDocument();
    expect(screen.getByTestId('update-btn')).toBeInTheDocument();
  });

  it('removing a chip does not open the popover', () => {
    const { onChange } = renderFilter({
      isOpen: undefined,
      selectedValues: ['snowflake', 'bigquery'],
      triggerDisplay: 'chips',
      triggerVariant: 'input',
    });

    const [removeSnowflake] = screen.getAllByRole('button', {
      name: 'Remove filter',
    });
    fireEvent.click(removeSnowflake);

    expect(onChange).toHaveBeenCalledWith(['bigquery']);
    expect(screen.queryByRole('menu')).not.toBeInTheDocument();
  });

  it('clicking the chips field trigger opens the popover', () => {
    renderFilter({
      isOpen: undefined,
      'data-testid': 'chips-trigger',
      selectedValues: ['snowflake'],
      triggerDisplay: 'chips',
      triggerVariant: 'input',
    });

    expect(screen.queryByRole('menu')).not.toBeInTheDocument();

    fireEvent.click(screen.getByTestId('chips-trigger'));

    expect(screen.getByRole('menu')).toBeInTheDocument();
  });

  it('pressing the trigger of an open filter closes it', () => {
    const onOpenChange = vi.fn();
    renderFilter({
      isOpen: undefined,
      'data-testid': 'filter-trigger',
      triggerVariant: 'button',
      onOpenChange,
    });
    const trigger = screen.getByTestId('filter-trigger');
    fireEvent.click(trigger);

    expect(screen.getByRole('menu')).toBeInTheDocument();

    // A real mouse click: detail 1, so React Aria does not treat the click as
    // a virtual (screen reader) press that reopens the menu.
    fireEvent.pointerDown(trigger, { pointerType: 'mouse' });
    fireEvent.click(trigger, { detail: 1 });

    expect(screen.queryByRole('menu')).not.toBeInTheDocument();
    expect(onOpenChange).toHaveBeenLastCalledWith(false);
  });

  it('pressing a chip remove button keeps an open filter open', () => {
    renderFilter({
      isOpen: undefined,
      'data-testid': 'chips-trigger',
      selectedValues: ['snowflake', 'bigquery'],
      triggerDisplay: 'chips',
      triggerVariant: 'input',
    });
    fireEvent.click(screen.getByTestId('chips-trigger'));
    const [removeSnowflake] = screen.getAllByRole('button', {
      name: 'Remove filter',
    });
    fireEvent.pointerDown(removeSnowflake, { pointerType: 'mouse' });

    expect(screen.getByRole('menu')).toBeInTheDocument();
  });

  it.each<[string, Partial<FilterSelectProps>]>([
    ['chips', { triggerDisplay: 'chips', triggerVariant: 'input' }],
    ['default', {}],
  ])(
    'keeps an open %s filter open when a late scroll event left its field in place',
    (_, triggerProps) => {
      renderFilter({
        isOpen: undefined,
        'data-testid': 'filter-trigger',
        ...triggerProps,
      });
      fireEvent.click(screen.getByTestId('filter-trigger'));

      fireEvent.scroll(document.body);

      expect(screen.getByRole('menu')).toBeInTheDocument();
    }
  );

  describe('removable chips', () => {
    const chipLabels = () =>
      screen.queryAllByTestId('filter-chip').map((chip) => chip.textContent);

    const removeChip = (label: string) => {
      const chip = screen
        .getAllByTestId('filter-chip')
        .find((element) => element.textContent === label) as HTMLElement;
      fireEvent.click(
        within(chip).getByRole('button', { name: 'Remove filter' })
      );
    };

    const openFilter = () =>
      fireEvent.click(screen.getByTestId('chips-trigger'));

    const renderChipsFilter = (
      initialProps: Partial<FilterSelectProps> = {}
    ) => {
      const onChange = vi.fn();
      // Feeds each commit back, as a form does.
      const EchoingParent = (props: Partial<FilterSelectProps>) => {
        const [selected, setSelected] = useState(['snowflake', 'bigquery']);

        return (
          <FilterSelect
            commitMode="staged"
            data-testid="chips-trigger"
            label="Service"
            options={OPTIONS}
            selectedValues={selected}
            triggerDisplay="chips"
            triggerVariant="input"
            onChange={(values) => {
              onChange(values);
              setSelected(values);
            }}
            {...props}
          />
        );
      };
      const { rerender } = render(<EchoingParent {...initialProps} />);

      return {
        onChange,
        rerender: (props: Partial<FilterSelectProps>) =>
          rerender(<EchoingParent {...initialProps} {...props} />),
      };
    };

    it('removing a chip waits for Apply and keeps the other staged picks', () => {
      const { onChange } = renderChipsFilter();
      openFilter();

      fireEvent.click(screen.getByTestId('redshift'));
      removeChip('Snowflake');

      expect(onChange).not.toHaveBeenCalled();
      expect(chipLabels()).toEqual(['BigQuery', 'Redshift']);

      fireEvent.click(screen.getByTestId('update-btn'));

      expect(onChange).toHaveBeenCalledTimes(1);
      expect(onChange).toHaveBeenCalledWith(['bigquery', 'redshift']);
      expect(chipLabels()).toEqual(['BigQuery', 'Redshift']);
    });

    it('cancelling brings a removed chip back', () => {
      const { onChange } = renderChipsFilter();
      openFilter();
      removeChip('Snowflake');

      expect(chipLabels()).toEqual(['BigQuery']);

      fireEvent.click(screen.getByTestId('close-btn'));

      expect(chipLabels()).toEqual(['Snowflake', 'BigQuery']);
      expect(onChange).not.toHaveBeenCalled();
    });

    it('a staged pick keeps its label after a search drops it from the options', () => {
      const { rerender } = renderChipsFilter({
        resolveMissingLabel: (value) => `Resolved ${value}`,
        onSearch: vi.fn(),
      });
      openFilter();
      fireEvent.click(screen.getByTestId('redshift'));

      rerender({ options: [OPTIONS[0], OPTIONS[1]] });

      expect(chipLabels()).toEqual([
        'Snowflake',
        'BigQuery',
        'Resolved redshift',
      ]);
    });

    it('stays open when losing a chip moves its field in a scrolled dialog', () => {
      renderChipsFilter();
      openFilter();
      const field = screen.getByTestId('chips-trigger')
        .parentElement as HTMLElement;
      vi.spyOn(field, 'getBoundingClientRect').mockImplementation(
        () => new DOMRect(0, chipLabels().length === 1 ? 22 : 0, 256, 40)
      );

      removeChip('Snowflake');
      fireEvent.scroll(document.body);

      expect(screen.getByRole('menu')).toBeInTheDocument();
      expect(chipLabels()).toEqual(['BigQuery']);
    });

    it('removing a chip in an open immediate filter still commits at once', () => {
      const { onChange } = renderChipsFilter({ commitMode: 'immediate' });
      openFilter();

      removeChip('Snowflake');

      expect(onChange).toHaveBeenCalledTimes(1);
      expect(onChange).toHaveBeenCalledWith(['bigquery']);
      expect(screen.getByRole('menu')).toBeInTheDocument();
    });

    it('removing a chip while closed commits at once, as there is no Apply', () => {
      const { onChange } = renderChipsFilter();

      removeChip('Snowflake');

      expect(onChange).toHaveBeenCalledTimes(1);
      expect(onChange).toHaveBeenCalledWith(['bigquery']);
      expect(chipLabels()).toEqual(['BigQuery']);
    });
  });

  it('closes an open chips filter when a scroll moves its field', () => {
    const onOpenChange = vi.fn();
    renderFilter({
      isOpen: undefined,
      'data-testid': 'chips-trigger',
      triggerDisplay: 'chips',
      triggerVariant: 'input',
      onOpenChange,
    });
    const trigger = screen.getByTestId('chips-trigger');
    fireEvent.click(trigger);
    vi.spyOn(
      trigger.parentElement as HTMLElement,
      'getBoundingClientRect'
    ).mockReturnValue(new DOMRect(0, -120, 256, 40));

    fireEvent.scroll(document.body);

    expect(screen.queryByRole('menu')).not.toBeInTheDocument();
    expect(onOpenChange).toHaveBeenLastCalledWith(false);
  });

  it('consumes Escape so a host drawer does not also dismiss', () => {
    const hostKeyDown = vi.fn();
    const onOpenChange = vi.fn();
    render(
      <div onKeyDown={hostKeyDown} onKeyDownCapture={hostKeyDown}>
        <FilterSelect
          isOpen
          searchable
          label="Service"
          options={OPTIONS}
          selectedValues={[]}
          onChange={() => undefined}
          onOpenChange={onOpenChange}
        />
      </div>
    );

    fireEvent.keyDown(screen.getByTestId('search-input'), { key: 'Escape' });

    expect(onOpenChange).toHaveBeenCalledWith(false);
    // The document-level capture listener stops the event before it reaches
    // any element handler — including the host's own capture handler.
    expect(hostKeyDown).not.toHaveBeenCalled();
  });

  it('pins the menu scroll while a mouse press is held on an option row', () => {
    renderFilter({ searchable: true, onSearch: vi.fn() });

    const menu = screen.getByRole('menu');
    const row = screen.getByTestId('redshift');
    menu.scrollTop = 845;

    const press = new Event('pointerdown', { bubbles: true });
    Object.defineProperty(press, 'pointerType', { value: 'mouse' });
    row.dispatchEvent(press);

    // React Aria resets the scroll position when focus enters the menu
    // mid-press; the pin must undo it within the same focusin dispatch.
    menu.scrollTop = 0;
    fireEvent.focusIn(menu);

    expect(menu.scrollTop).toBe(845);

    const release = new Event('pointerup', { bubbles: true });
    row.dispatchEvent(release);
    menu.scrollTop = 0;
    fireEvent.focusIn(menu);

    expect(menu.scrollTop).toBe(0);
  });

  it('does not pin the menu scroll for a touch press', () => {
    renderFilter({ searchable: true, onSearch: vi.fn() });

    const menu = screen.getByRole('menu');
    menu.scrollTop = 845;

    const press = new Event('pointerdown', { bubbles: true });
    Object.defineProperty(press, 'pointerType', { value: 'touch' });
    screen.getByTestId('redshift').dispatchEvent(press);

    menu.scrollTop = 0;
    fireEvent.focusIn(menu);

    expect(menu.scrollTop).toBe(0);
  });

  it('shows the empty state alongside the null row when no options match', () => {
    renderFilter({
      emptyState: 'No data available.',
      nullOption: { value: 'null-key', label: 'No Tier' },
      options: [],
      searchable: true,
      onSearch: vi.fn(),
    });

    expect(screen.getByText('No Tier')).toBeInTheDocument();
    expect(screen.getByText('No data available.')).toBeInTheDocument();
  });

  it('shows the placeholder on an empty input trigger', () => {
    renderFilter({
      isOpen: false,
      placeholder: 'Choose services',
      selectedValues: [],
      triggerVariant: 'input',
    });

    expect(screen.getByText('Choose services')).toBeInTheDocument();
  });
  it('marks single-select rows with a radio and keeps the row untinted', () => {
    renderFilter({
      selectionMode: 'single',
      selectedValues: ['bigquery'],
      showRadio: true,
    });

    const row = screen.getByTestId('bigquery');

    expect(row).toHaveAttribute('aria-checked', 'true');
    expect(row.querySelector('.tw\\:bg-brand-solid')).not.toBeNull();
    // The indicator owns selection, so the row background is suppressed.
    expect(row.className).toMatch(/\[&>div\]:bg-(transparent|primary_hover)!/);
  });

  it('does not unpick a radio row clicked again', () => {
    const { onChange } = renderFilter({
      selectionMode: 'single',
      selectedValues: ['bigquery'],
      showRadio: true,
    });

    fireEvent.click(screen.getByTestId('bigquery'));

    expect(onChange).not.toHaveBeenCalledWith([]);
  });

  it('shows a Clear footer on a radio single select that closes it', () => {
    const onOpenChange = vi.fn();
    const { onChange } = renderFilter({
      showRadio: true,
      onOpenChange,
      selectionMode: 'single',
      selectedValues: ['bigquery'],
    });

    expect(screen.getByTestId('selected-count')).toHaveTextContent(
      '1 selected'
    );

    fireEvent.click(screen.getByRole('button', { name: 'Clear' }));

    expect(onChange).toHaveBeenCalledWith([]);
    expect(onOpenChange).toHaveBeenCalledWith(false);
  });

  it('opens from a custom trigger and focuses its search box', async () => {
    const onOpenChange = vi.fn();
    renderFilter({
      isOpen: undefined,
      searchable: true,
      trigger: <button type="button">Edit</button>,
      onOpenChange,
    });

    expect(screen.queryByTestId('drop-down-menu')).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Edit' }));

    expect(onOpenChange).toHaveBeenCalledWith(true);
    expect(screen.getByTestId('drop-down-menu')).toBeInTheDocument();
    // A synthetic click reads as virtual modality, which defers focus a tick.
    await waitFor(() =>
      expect(screen.getByTestId('search-input')).toHaveFocus()
    );
  });

  it('stays open from a custom trigger when the page scrolls', () => {
    const onOpenChange = vi.fn();
    renderFilter({
      isOpen: undefined,
      trigger: <button type="button">Edit</button>,
      onOpenChange,
    });

    fireEvent.click(screen.getByRole('button', { name: 'Edit' }));
    fireEvent.scroll(document);

    expect(screen.getByTestId('drop-down-menu')).toBeInTheDocument();
    expect(onOpenChange).not.toHaveBeenCalledWith(false);
  });

  it('disables the built-in trigger', () => {
    renderFilter({
      isDisabled: true,
      isOpen: undefined,
      triggerVariant: 'input',
    });

    expect(screen.getByRole('button')).toBeDisabled();
  });

  it('applies className to the wrapper of a custom trigger', () => {
    renderFilter({
      className: 'tw:flex tw:w-full',
      isOpen: undefined,
      trigger: <button type="button">Edit</button>,
    });

    expect(
      screen.getByRole('button', { name: 'Edit' }).parentElement
    ).toHaveClass('tw:flex', 'tw:w-full');
  });

  it('keeps the built-in trigger when the custom trigger is null', () => {
    renderFilter({ isOpen: undefined, trigger: null, triggerVariant: 'input' });

    expect(screen.getByTestId('search-dropdown-Service')).toBeInTheDocument();
  });

  it('names the built-in trigger by an external label and its value', () => {
    render(
      <>
        <span id="field-label">Field value</span>
        <FilterSelect
          aria-labelledby="field-label"
          label="Service"
          options={OPTIONS}
          selectedValues={['bigquery']}
          selectionMode="single"
          triggerVariant="input"
          onChange={vi.fn()}
        />
      </>
    );

    expect(
      screen.getByRole('button', { name: 'Field value BigQuery' })
    ).toBeInTheDocument();
  });

  it('asks for the next page once the menu is scrolled to its end', () => {
    const onLoadMore = vi.fn();
    renderFilter({ onLoadMore });
    const menu = screen.getByRole('menu');
    Object.defineProperties(menu, {
      scrollHeight: { configurable: true, value: 400 },
      clientHeight: { configurable: true, value: 200 },
    });

    menu.scrollTop = 50;
    fireEvent.scroll(menu);

    expect(onLoadMore).not.toHaveBeenCalled();

    menu.scrollTop = 200;
    fireEvent.scroll(menu);

    expect(onLoadMore).toHaveBeenCalledTimes(1);
  });

  it('shows a loading row while the next page loads', () => {
    renderFilter({ isLoadingMore: true });

    expect(
      screen.getByRole('status', { name: 'Loading…' })
    ).toBeInTheDocument();
  });

  it('shows a row description under its label, always visible', () => {
    renderFilter({
      options: [
        { value: 't1', label: 'Tier1', description: 'Critical source' },
      ],
    });

    const row = screen.getByTestId('t1');

    expect(within(row).getByText('Tier1')).toBeInTheDocument();
    expect(within(row).getByText('Critical source')).toBeInTheDocument();
    expect(screen.queryByTestId('t1-expand')).not.toBeInTheDocument();
  });

  it('lets menuClassName replace the default list height cap', () => {
    renderFilter({ menuClassName: 'tw:max-h-104' });

    const menu = screen.getByRole('menu');

    expect(menu).toHaveClass('tw:max-h-104');
    expect(menu).not.toHaveClass('tw:max-h-64');
  });

  describe('row details', () => {
    const TIERS = [
      { value: 't1', label: 'Tier1', details: 'Critical metrics' },
      { value: 't2', label: 'Tier2', details: 'Important datasets' },
    ];

    it('expands a row from its chevron without selecting it', () => {
      const { onChange } = renderFilter({
        options: TIERS,
        selectionMode: 'single',
        showRadio: true,
      });

      expect(screen.queryByText('Important datasets')).not.toBeInTheDocument();

      fireEvent.click(screen.getByTestId('t2-expand'));

      expect(screen.getByText('Important datasets')).toBeInTheDocument();
      expect(onChange).not.toHaveBeenCalled();
    });

    it('opens with the selected row expanded', () => {
      renderFilter({
        options: TIERS,
        selectedValues: ['t1'],
        selectionMode: 'single',
        showRadio: true,
      });

      expect(screen.getByText('Critical metrics')).toBeInTheDocument();
      expect(screen.queryByText('Important datasets')).not.toBeInTheDocument();
    });

    it('collapses the selected row from its chevron', () => {
      renderFilter({
        options: TIERS,
        selectedValues: ['t1'],
        selectionMode: 'single',
        showRadio: true,
      });

      fireEvent.click(screen.getByTestId('t1-expand'));

      expect(screen.queryByText('Critical metrics')).not.toBeInTheDocument();
    });

    it('expands and collapses the focused row with the arrow keys', () => {
      renderFilter({
        options: TIERS,
        selectionMode: 'single',
        showRadio: true,
      });
      const row = screen.getByTestId('t2');

      fireEvent.keyDown(row, { key: 'ArrowRight' });

      expect(screen.getByText('Important datasets')).toBeInTheDocument();

      fireEvent.keyDown(row, { key: 'ArrowLeft' });

      expect(screen.queryByText('Important datasets')).not.toBeInTheDocument();
    });
  });
});

describe('DropdownStagedFooter', () => {
  it('disables Apply only when isApplyDisabled is set', () => {
    const onApply = vi.fn();
    const { rerender } = render(
      <DropdownStagedFooter
        isApplyDisabled
        count={1}
        onApply={onApply}
        onCancel={vi.fn()}
        onClear={vi.fn()}
      />
    );

    expect(screen.getByTestId('update-btn')).toBeDisabled();

    rerender(
      <DropdownStagedFooter
        count={1}
        onApply={onApply}
        onCancel={vi.fn()}
        onClear={vi.fn()}
      />
    );

    expect(screen.getByTestId('update-btn')).toBeEnabled();
  });
});
