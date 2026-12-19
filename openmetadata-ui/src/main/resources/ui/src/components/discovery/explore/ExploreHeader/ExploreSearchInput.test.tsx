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

import { fireEvent, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import type { ComponentProps, FormEvent } from 'react';
import { useRef, useState } from 'react';
import { ExploreSearchInput } from './ExploreSearchInput';

jest.mock('@openmetadata/ui-core-components', () => {
  const actual = jest.requireActual<
    typeof import('@openmetadata/ui-core-components')
  >('@openmetadata/ui-core-components');
  const react = jest.requireActual<typeof import('react')>('react');

  return {
    ...actual,
    SelectPopover: (props: ComponentProps<typeof actual.SelectPopover>) =>
      react.createElement(actual.SelectPopover, {
        ...props,
        'data-classname-type': typeof props.className,
      } as ComponentProps<typeof actual.SelectPopover>),
  };
});

jest.mock('react-i18next', () => ({
  useTranslation: () => ({
    t: (key: string) => key,
  }),
}));

jest.mock('../../../../components/AppBar/Suggestions', () => ({
  __esModule: true,
  default: () => <button type="button">Suggestion</button>,
}));

const SearchInputHarness = ({ isDisabled }: { isDisabled?: boolean }) => {
  const searchContainerRef = useRef<HTMLFormElement>(null);
  const [searchValue, setSearchValue] = useState('');
  const [isSearchBoxOpen, setIsSearchBoxOpen] = useState(false);

  return (
    <ExploreSearchInput
      isNLPEnabled
      isDisabled={isDisabled}
      isNLPActive={false}
      isSearchBoxOpen={isSearchBoxOpen}
      searchContainerRef={searchContainerRef}
      searchValue={searchValue}
      suggestionSearch={searchValue}
      onClearSearch={jest.fn()}
      onNLPToggle={jest.fn()}
      onSearchBoxOpenChange={setIsSearchBoxOpen}
      onSearchChange={(value) => {
        setSearchValue(value);
        setIsSearchBoxOpen(Boolean(value));
      }}
      onSubmit={(event: FormEvent<HTMLFormElement>) => event.preventDefault()}
      onSuggestionSelect={jest.fn()}
    />
  );
};

describe('ExploreSearchInput', () => {
  it('does not render an Ask Collate action', () => {
    render(<SearchInputHarness />);

    expect(
      screen.queryByTestId('explore-ask-collate-button')
    ).not.toBeInTheDocument();
  });

  it('renders the / shortcut hint', () => {
    render(<SearchInputHarness />);

    const shortcut = screen.getByTestId('explore-search-shortcut');

    expect(shortcut).toHaveAttribute('aria-hidden', 'true');
    expect(shortcut.querySelector('svg')).toBeInTheDocument();
  });

  it('focuses the search when / is pressed outside a text field', () => {
    render(<SearchInputHarness />);

    const searchInput = screen.getByRole('textbox');
    const notPrevented = fireEvent.keyDown(document.body, { key: '/' });

    expect(searchInput).toHaveFocus();
    expect(notPrevented).toBe(false);
  });

  it('leaves / alone while typing in another field', () => {
    render(
      <>
        <input aria-label="other" />
        <SearchInputHarness />
      </>
    );

    const otherInput = screen.getByRole('textbox', { name: 'other' });
    otherInput.focus();
    const notPrevented = fireEvent.keyDown(otherInput, { key: '/' });

    expect(otherInput).toHaveFocus();
    expect(notPrevented).toBe(true);
  });

  it('ignores / when the search is disabled', () => {
    render(<SearchInputHarness isDisabled />);

    const notPrevented = fireEvent.keyDown(document.body, { key: '/' });

    expect(notPrevented).toBe(true);
    expect(
      screen.queryByTestId('explore-search-shortcut')
    ).not.toBeInTheDocument();
  });

  it('turns off browser autocomplete so it does not cover the suggestions', () => {
    render(<SearchInputHarness />);

    expect(screen.getByRole('textbox')).toHaveAttribute('autocomplete', 'off');
  });

  it('leaves the shortcut for the global Ask Collate listener', () => {
    render(<SearchInputHarness />);

    const globalShortcutHandler = jest.fn();
    window.addEventListener('keydown', globalShortcutHandler);

    fireEvent.keyDown(window, { key: 'k', metaKey: true });

    expect(globalShortcutHandler).toHaveBeenCalledTimes(1);

    window.removeEventListener('keydown', globalShortcutHandler);
  });

  it('uses the prefixed placeholder color utility only once', () => {
    render(<SearchInputHarness />);

    const searchInput = screen.getByRole('textbox');

    expect(searchInput).toHaveClass('tw:placeholder:text-placeholder');
    expect(searchInput).not.toHaveClass('placeholder:tw:text-tertiary');
  });

  it('keeps the search input editable while showing suggestions', async () => {
    const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });
    render(<SearchInputHarness />);

    const searchInput = screen.getByRole('textbox');
    await user.click(searchInput);
    await user.type(searchInput, 'orders');

    expect(searchInput).toBeInTheDocument();
    expect(
      await screen.findByTestId('explore-search-popover')
    ).toBeInTheDocument();
    expect(searchInput).toHaveFocus();
    expect(searchInput).toHaveValue('orders');
  });

  it('delegates transition-state classes to the core popover', async () => {
    const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });
    render(<SearchInputHarness />);

    const searchInput = screen.getByRole('textbox');
    await user.type(searchInput, 'orders');

    const popover = await screen.findByTestId('explore-search-popover');

    expect(popover).toHaveAttribute('data-classname-type', 'string');
  });

  it('closes the suggestions when interacting outside the search input', async () => {
    const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });
    render(<SearchInputHarness />);

    const searchInput = screen.getByRole('textbox');
    await user.click(searchInput);
    await user.type(searchInput, 'orders');

    expect(
      await screen.findByTestId('explore-search-popover')
    ).toBeInTheDocument();

    await user.click(document.body);

    expect(
      screen.queryByTestId('explore-search-popover')
    ).not.toBeInTheDocument();
  });
});
