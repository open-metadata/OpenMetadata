import { fireEvent, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ComboBox } from './combobox';
import type { SelectItemType } from './select';
import { SelectItem } from './select-item';

// The test env registers no i18n backend, so resolve the empty-state key to its
// en-us text; every other key falls through as the raw key.
vi.mock('react-i18next', () => ({
  useTranslation: () => ({
    t: (key: string, options?: { entity?: string }) =>
      key === 'label.no-entity-found' ? `No ${options?.entity} found` : key,
  }),
}));

describe('ComboBox', () => {
  it('keeps the native input text transparent when disabled', () => {
    const items = [{ id: 'email', label: 'Email' }];

    render(
      <ComboBox
        isDisabled
        aria-label="Destination"
        defaultSelectedKey="email"
        items={items}>
        {(item) => <SelectItem id={item.id}>{item.label}</SelectItem>}
      </ComboBox>
    );

    const input = screen.getByRole('combobox');

    expect(input).toHaveClass('tw:text-transparent');
    expect(input).not.toHaveClass('tw:disabled:text-disabled');
  });

  it('does not open the options when disabled', () => {
    const items = [{ id: 'email', label: 'Email' }];

    render(
      <ComboBox
        isDisabled
        aria-label="Destination"
        defaultSelectedKey="email"
        items={items}>
        {(item) => <SelectItem id={item.id}>{item.label}</SelectItem>}
      </ComboBox>
    );

    const input = screen.getByRole('combobox');

    fireEvent.pointerDown(input.parentElement as HTMLElement);

    expect(screen.queryByRole('listbox')).not.toBeInTheDocument();
  });

  it('clears the typed text and selection when allowClear is set', () => {
    const items = [{ id: 'email', label: 'Email' }];
    const onInputChange = vi.fn();
    const onSelectionChange = vi.fn();

    render(
      <ComboBox
        allowClear
        aria-label="Destination"
        defaultSelectedKey="email"
        items={items}
        onInputChange={onInputChange}
        onSelectionChange={onSelectionChange}>
        {(item) => <SelectItem id={item.id}>{item.label}</SelectItem>}
      </ComboBox>
    );

    fireEvent.click(screen.getByTestId('combobox-clear'));

    expect(onSelectionChange).toHaveBeenCalledWith(null);
    expect(onInputChange).toHaveBeenLastCalledWith('');
    expect(screen.getByRole('combobox')).toHaveValue('');
    expect(screen.queryByTestId('combobox-clear')).not.toBeInTheDocument();
  });

  it('hides the clear button while the input is empty', () => {
    render(
      <ComboBox allowClear aria-label="Destination" items={[]}>
        {(item) => <SelectItem id={item.id}>{item.label}</SelectItem>}
      </ComboBox>
    );

    expect(screen.queryByTestId('combobox-clear')).not.toBeInTheDocument();
  });
});

// Async callers grow the list a page at a time. Past the threshold the listbox, not the popover, is the scroller,
// so the offset has to move with it or the list jumps back to the top when a page lands.
describe('ComboBox – scroll position across the virtualization threshold', () => {
  const ROW_HEIGHT = 40;
  const OPTIONS = Array.from({ length: 150 }, (_, i) => ({
    id: `value-${i}`,
    label: `Option ${i}`,
  }));

  const renderWithItems = (items: SelectItemType[]) => (
    <ComboBox aria-label="Destination" items={items}>
      {(item) => <SelectItem id={item.id}>{item.label}</SelectItem>}
    </ComboBox>
  );

  beforeEach(() => {
    vi.spyOn(HTMLElement.prototype, 'clientHeight', 'get').mockReturnValue(320);
    vi.spyOn(HTMLElement.prototype, 'clientWidth', 'get').mockReturnValue(400);
    vi.spyOn(HTMLElement.prototype, 'scrollHeight', 'get').mockReturnValue(
      ROW_HEIGHT
    );
    vi.spyOn(HTMLElement.prototype, 'scrollWidth', 'get').mockReturnValue(400);
  });

  afterEach(() => {
    vi.restoreAllMocks();
  });

  it('keeps the scroll position when a loaded page crosses the threshold', async () => {
    const { rerender } = render(renderWithItems(OPTIONS.slice(0, 100)));

    await userEvent.click(screen.getByRole('combobox'));

    const popover = screen.getByRole('listbox').parentElement as HTMLElement;
    const scrolledTo = 90 * ROW_HEIGHT;
    popover.scrollTop = scrolledTo;
    fireEvent.scroll(popover);

    rerender(renderWithItems(OPTIONS));

    expect(screen.getByRole('listbox').scrollTop).toBe(scrolledTo);
  });

  it('opens the list at the top when a cleared search takes it past the threshold', async () => {
    const { rerender } = render(renderWithItems(OPTIONS.slice(0, 100)));
    const input = screen.getByRole('combobox');

    await userEvent.click(input);

    const popover = screen.getByRole('listbox').parentElement as HTMLElement;
    popover.scrollTop = 90 * ROW_HEIGHT;
    fireEvent.scroll(popover);

    await userEvent.type(input, 'Option 14');
    rerender(
      renderWithItems(
        OPTIONS.filter((option) => option.label.includes('Option 14'))
      )
    );
    await userEvent.clear(input);
    rerender(renderWithItems(OPTIONS));

    expect(screen.getByRole('listbox').scrollTop).toBe(0);
  });
});

describe('ComboBox – empty and loading states', () => {
  const renderEmpty = (props: {
    isLoading?: boolean;
    entityLabel?: string;
    allowsEmptyCollection?: boolean;
  }) =>
    render(
      <ComboBox aria-label="Owner" items={[]} {...props}>
        {(item) => <SelectItem id={item.id}>{item.label}</SelectItem>}
      </ComboBox>
    );

  it('shows loading instead of the empty state while isLoading', async () => {
    renderEmpty({ isLoading: true, entityLabel: 'Owners' });

    await userEvent.click(screen.getByRole('combobox'));

    expect(await screen.findByRole('status')).toBeInTheDocument();
    expect(screen.queryByText('No Owners found')).not.toBeInTheDocument();
  });

  it('hides earlier results while a new search is loading', async () => {
    render(
      <ComboBox
        isLoading
        aria-label="Owner"
        items={[{ id: 'alice', label: 'Alice' }]}>
        {(item) => <SelectItem id={item.id}>{item.label}</SelectItem>}
      </ComboBox>
    );

    await userEvent.click(screen.getByRole('combobox'));

    expect(await screen.findByRole('status')).toBeInTheDocument();
    expect(screen.queryByText('Alice')).not.toBeInTheDocument();
  });

  it('keeps the empty state open after an async search returns nothing', async () => {
    const renderList = (isLoading: boolean) => (
      <ComboBox aria-label="Owner" isLoading={isLoading} items={[]}>
        {(item) => <SelectItem id={item.id}>{item.label}</SelectItem>}
      </ComboBox>
    );
    const { rerender } = render(renderList(true));

    await userEvent.click(screen.getByRole('combobox'));
    await screen.findByRole('status');

    rerender(renderList(false));

    expect(await screen.findByText('label.no-data-found')).toBeInTheDocument();
  });

  it('names the entity in the empty state once loading ends', async () => {
    const renderList = (isLoading: boolean) => (
      <ComboBox
        aria-label="Owner"
        entityLabel="Owners"
        isLoading={isLoading}
        items={[]}>
        {(item) => <SelectItem id={item.id}>{item.label}</SelectItem>}
      </ComboBox>
    );
    const { rerender } = render(renderList(true));

    await userEvent.click(screen.getByRole('combobox'));
    await screen.findByRole('status');

    rerender(renderList(false));

    expect(await screen.findByText('No Owners found')).toBeInTheDocument();
  });
});
