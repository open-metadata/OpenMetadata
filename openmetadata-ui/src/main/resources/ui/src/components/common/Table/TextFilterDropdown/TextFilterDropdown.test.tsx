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
import { fireEvent, render, screen } from '@testing-library/react';
import { FilterDropdownProps } from '../Table.interface';
import { TextFilterDropdown } from './TextFilterDropdown.component';

const press = (element: HTMLElement) => {
  fireEvent.pointerDown(element, {
    button: 0,
    pointerId: 1,
    pointerType: 'mouse',
  });
  fireEvent.pointerUp(element, {
    button: 0,
    pointerId: 1,
    pointerType: 'mouse',
  });
  fireEvent.click(element);
};

const renderDropdown = (overrides: Partial<FilterDropdownProps> = {}) => {
  const props: FilterDropdownProps = {
    clearFilters: jest.fn(),
    close: jest.fn(),
    confirm: jest.fn(),
    prefixCls: '',
    selectedKeys: [],
    setSelectedKeys: jest.fn(),
    visible: true,
    ...overrides,
  };
  render(<TextFilterDropdown {...props} />);

  return props;
};

const typeText = (value: string) =>
  fireEvent.change(screen.getByTestId('text-filter-input'), {
    target: { value },
  });

describe('TextFilterDropdown', () => {
  it('starts from the applied value', () => {
    renderDropdown({ selectedKeys: ['order'] });

    expect(screen.getByTestId('text-filter-input')).toHaveValue('order');
  });

  it('keeps browser autofill off the filter input', () => {
    renderDropdown();

    expect(screen.getByTestId('text-filter-input')).toHaveAttribute(
      'autocomplete',
      'off'
    );
  });

  it('applies the trimmed text and confirms', () => {
    const props = renderDropdown();

    typeText('  order_id  ');
    fireEvent.submit(screen.getByTestId('text-filter-dropdown'));

    expect(props.setSelectedKeys).toHaveBeenCalledWith(['order_id']);
    expect(props.confirm).toHaveBeenCalledTimes(1);
  });

  it('applies no keys for blank text', () => {
    const props = renderDropdown({ selectedKeys: ['order'] });

    typeText('   ');
    fireEvent.submit(screen.getByTestId('text-filter-dropdown'));

    expect(props.setSelectedKeys).toHaveBeenCalledWith([]);
    expect(props.confirm).toHaveBeenCalledTimes(1);
  });

  it('clears the filter and closes on reset', () => {
    const props = renderDropdown({ selectedKeys: ['order'] });

    press(screen.getByTestId('text-filter-reset'));

    expect(screen.getByTestId('text-filter-input')).toHaveValue('');
    expect(props.clearFilters).toHaveBeenCalledTimes(1);
    expect(props.close).toHaveBeenCalledTimes(1);
    expect(props.confirm).not.toHaveBeenCalled();
  });
});
