/*
 *  Copyright 2022 Collate.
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

import { act, fireEvent, render, screen } from '@testing-library/react';
import Searchbar from './SearchBar.component';

const mockOnUserSearch = jest.fn();

jest.mock('../Loader/Loader', () => {
  return jest.fn().mockReturnValue(<p>Loader</p>);
});

jest.mock('lodash', () => ({
  ...jest.requireActual('lodash'),
  // Run immediately; `cancel` is called on unmount.
  debounce: (fn: () => void) => Object.assign(fn, { cancel: jest.fn() }),
}));

const mockSetFilters = jest.fn();

jest.mock('../../../hooks/useTableFilters', () => ({
  useTableFilters: jest.fn().mockImplementation(() => ({
    setFilters: mockSetFilters,
  })),
}));

describe('Test Searchbar Component', () => {
  it('Renders the searchbar with the search text sent to it', async () => {
    act(() => {
      const onSearch = jest.fn();
      render(<Searchbar searchValue="Test Search" onSearch={onSearch} />);
    });
    const searchElement = screen.getByTestId('searchbar') as HTMLInputElement;

    expect(searchElement.value).toBe('Test Search');
  });

  it('Renders the searchbar with blank text if the search text is blank or not sent', async () => {
    const onSearch = jest.fn();
    render(<Searchbar onSearch={onSearch} />);
    const searchElement = await screen.findByTestId('searchbar');

    expect(searchElement).toHaveValue('');
  });

  it('turns off browser autocomplete on the search input', () => {
    render(<Searchbar onSearch={jest.fn()} />);

    expect(screen.getByTestId('searchbar')).toHaveAttribute(
      'autocomplete',
      'off'
    );
  });

  it('Renders the user typed text when a change event is fired', async () => {
    const onSearch = jest.fn();

    act(() => {
      render(
        <Searchbar showLoadingStatus label="Test Label" onSearch={onSearch} />
      );
    });
    const searchElement = screen.getByTestId('searchbar') as HTMLInputElement;

    expect(searchElement.value).toBe('');
    expect(screen.getByText('Test Label')).toBeInTheDocument();

    act(() => {
      fireEvent.focus(searchElement);

      fireEvent.change(searchElement, { target: { value: 'Test Search' } });

      fireEvent.blur(searchElement);
    });

    expect(searchElement.value).toBe('Test Search');
  });

  it('Calls the callback function on keyup after timer runs out', async () => {
    const onUserSearch = jest.fn();

    await act(async () => {
      render(<Searchbar typingInterval={1000} onSearch={onUserSearch} />);
    });
    const searchElement = screen.getByTestId('searchbar') as HTMLInputElement;

    expect(searchElement.value).toBe('');

    fireEvent.change(searchElement, { target: { value: 'Test Search' } });

    expect(searchElement.value).toBe('Test Search');
  });

  it('should handle search input with debounce', async () => {
    render(<Searchbar typingInterval={1000} onSearch={mockOnUserSearch} />);

    const searchInput = screen.getByTestId('searchbar');
    fireEvent.change(searchInput, { target: { value: 'test' } });

    // Should not call immediately
    // expect(mockOnUserSearch).not.toHaveBeenCalled();

    expect(mockOnUserSearch).toHaveBeenCalledWith('test');
  });

  it('shows the default placeholder and no label when neither is passed', () => {
    const { container } = render(<Searchbar onSearch={jest.fn()} />);

    expect(screen.getByTestId('searchbar')).toHaveAttribute(
      'placeholder',
      'label.search...'
    );
    expect(
      container.querySelector('[data-testid="search-bar-container"] > span')
    ).toBeNull();
  });

  it('declares its defaults without function-component defaultProps', () => {
    const consoleError = jest.spyOn(console, 'error').mockImplementation();

    // React warns once per component per module instance, so a fresh
    // registry keeps earlier renders in this file from hiding the warning.
    jest.isolateModules(() => {
      const React = jest.requireActual<typeof import('react')>('react');
      const { createRoot } =
        jest.requireActual<typeof import('react-dom/client')>(
          'react-dom/client'
        );
      const FreshSearchbar = jest.requireActual<
        typeof import('./SearchBar.component')
      >('./SearchBar.component').default;
      const root = createRoot(document.createElement('div'));

      React.act(() => {
        root.render(
          React.createElement(FreshSearchbar, { onSearch: jest.fn() })
        );
      });
      React.act(() => root.unmount());
    });

    const defaultPropsWarnings = consoleError.mock.calls.filter((args) =>
      String(args[0]).includes('Support for defaultProps')
    );
    consoleError.mockRestore();

    expect(defaultPropsWarnings).toEqual([]);
  });

  it('should update search value when searchValue prop changes', () => {
    const { rerender } = render(
      <Searchbar searchValue="initial" onSearch={mockOnUserSearch} />
    );

    expect(screen.getByTestId('searchbar')).toHaveValue('initial');

    rerender(<Searchbar searchValue="updated" onSearch={mockOnUserSearch} />);

    expect(screen.getByTestId('searchbar')).toHaveValue('updated');
  });
});
