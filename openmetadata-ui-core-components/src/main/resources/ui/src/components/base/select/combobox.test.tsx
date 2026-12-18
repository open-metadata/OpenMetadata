import { fireEvent, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';
import { ComboBox } from './combobox';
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
