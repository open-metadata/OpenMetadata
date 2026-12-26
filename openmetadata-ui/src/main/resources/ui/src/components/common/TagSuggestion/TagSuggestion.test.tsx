/*
 *  Copyright 2024 Collate.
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
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { TagSource } from '../../../generated/entity/data/container';
import { TagLabel } from '../../../generated/type/tagLabel';
import TagSuggestion from './TagSuggestion';
import { MOCK_GLOSSARY_OPTIONS, MOCK_TAG_OPTIONS } from './TagSuggestion.mock';

const mockGetTags = jest.fn();
const mockFetchGlossaryList = jest.fn();
const mockEnsureComboboxMenuOpen = jest.fn();

jest.mock('../../../utils/TagClassBase', () => ({
  __esModule: true,
  default: {
    getTags: (...args: unknown[]) => mockGetTags(...args),
  },
}));

jest.mock('../../../utils/formPureUtils', () => ({
  ...jest.requireActual('../../../utils/formPureUtils'),
  ensureComboboxMenuOpen: (...args: unknown[]) =>
    mockEnsureComboboxMenuOpen(...args),
}));

const mockGlossaryTermPicker = jest.fn();
jest.mock('../GlossaryTermPicker/GlossaryTermPicker', () => ({
  __esModule: true,
  default: (props: Record<string, unknown>) => {
    mockGlossaryTermPicker(props, {});

    return <div data-testid="glossary-term-picker" />;
  },
}));

jest.mock('../../../utils/TagsUtils', () => ({
  __esModule: true,
  fetchGlossaryList: (...args: unknown[]) => mockFetchGlossaryList(...args),
}));

jest.mock('lodash', () => {
  const original = jest.requireActual('lodash');

  return {
    ...original,
    debounce: (fn: (...args: unknown[]) => unknown) => {
      const debounced = (...args: unknown[]) => fn(...args);

      debounced.cancel = () => {};

      return debounced;
    },
  };
});

type MockItem = { id: string; label: string; supportingText?: string };

jest.mock('@openmetadata/ui-core-components', () => {
  const { useState } = jest.requireActual('react');

  const Autocomplete = ({
    items = [],
    isLoading,
    selectedItems,
    onItemInserted,
    onItemCleared,
    onSearchChange,
    label,
    placeholder,
  }: {
    items?: MockItem[];
    isLoading?: boolean;
    label?: string;
    onItemCleared?: (key: string) => void;
    onItemInserted?: (key: string) => void;
    onSearchChange?: (value: string) => void;
    placeholder?: string;
    selectedItems: MockItem[];
  }) => {
    const listboxId = 'mock-autocomplete-listbox';
    const [open, setOpen] = useState(false);
    const [inputValue, setInputValue] = useState('');

    const handleInputChange = (e: React.ChangeEvent<HTMLInputElement>) => {
      setInputValue(e.target.value);
      onSearchChange?.(e.target.value);
    };

    const handleOptionClick = (id: string) => {
      onItemInserted?.(id);
      setOpen(false);
      setInputValue('');
    };

    return (
      <div>
        {label && (
          // eslint-disable-next-line jsx-a11y/label-has-for -- test mock caption
          <label>{label}</label>
        )}
        <input
          aria-controls={listboxId}
          aria-expanded={open}
          aria-label="Tags"
          placeholder={placeholder}
          role="combobox"
          value={inputValue}
          onChange={handleInputChange}
          onFocus={() => setOpen(true)}
          onMouseDown={() => setOpen(true)}
        />
        {selectedItems.map((item) => (
          <span data-testid="tag-chip" key={item.id}>
            {item.label}
            <button
              data-testid="tag-chip-delete"
              onClick={() => onItemCleared?.(item.id)}>
              x
            </button>
          </span>
        ))}
        {isLoading && <div role="status" />}
        {open && !isLoading && items.length > 0 && (
          <select multiple id={listboxId} size={items.length}>
            {items.map((item) => (
              <option
                data-testid={`tag-option-${item.id}`}
                key={item.id}
                value={item.id}
                onClick={() => handleOptionClick(item.id)}>
                {[item.label, item.supportingText].filter(Boolean).join(' | ')}
              </option>
            ))}
          </select>
        )}
      </div>
    );
  };

  Autocomplete.Item = ({
    id,
    label,
    supportingText,
  }: {
    id: string;
    label: string;
    supportingText?: string;
  }) => ({ id, label, supportingText });

  const BadgeWithButton = ({ children }: { children?: React.ReactNode }) => (
    <span>{children}</span>
  );

  const Dot = () => <span data-testid="dot" />;

  return { Autocomplete, BadgeWithButton, Dot };
});

describe('TagSuggestion', () => {
  const mockOnChange = jest.fn();

  beforeEach(() => {
    jest.clearAllMocks();
    mockGetTags.mockResolvedValue({
      data: MOCK_TAG_OPTIONS,
      paging: { total: 3 },
    });
    mockFetchGlossaryList.mockResolvedValue({
      data: MOCK_GLOSSARY_OPTIONS,
      paging: { total: 2 },
    });
  });

  it('should render the component', async () => {
    render(<TagSuggestion onChange={mockOnChange} />);

    await waitFor(() => {
      expect(screen.getByTestId('tag-suggestion')).toBeInTheDocument();
    });
  });

  it('should render with custom label', async () => {
    render(<TagSuggestion label="Tags" onChange={mockOnChange} />);

    await waitFor(() => {
      expect(screen.getByText('Tags')).toBeInTheDocument();
    });
  });

  it('should fetch and display options when input is focused', async () => {
    render(<TagSuggestion onChange={mockOnChange} />);

    const input = screen.getByRole('combobox');

    fireEvent.mouseDown(input);

    await waitFor(() => {
      expect(screen.getByRole('listbox')).toBeInTheDocument();
    });

    expect(screen.getByText('Personal | Personal Data')).toBeInTheDocument();
    expect(
      screen.getByText('PII | Personally Identifiable Information')
    ).toBeInTheDocument();
    expect(screen.getByText('Sensitive | Sensitive Data')).toBeInTheDocument();
  });

  it('should call getTags with search text when input changes', async () => {
    mockGetTags.mockResolvedValue({
      data: [MOCK_TAG_OPTIONS[0], MOCK_TAG_OPTIONS[1]],
      paging: { total: 2 },
    });

    render(<TagSuggestion onChange={mockOnChange} />);

    const input = screen.getByRole('combobox');

    fireEvent.change(input, { target: { value: 'Personal' } });

    await waitFor(() => {
      expect(mockGetTags).toHaveBeenCalledWith('Personal', 1, true);
    });
  });

  it('should display options returned from server search', async () => {
    mockGetTags.mockResolvedValue({
      data: [MOCK_TAG_OPTIONS[2]],
      paging: { total: 1 },
    });

    render(<TagSuggestion onChange={mockOnChange} />);

    const input = screen.getByRole('combobox');

    fireEvent.change(input, { target: { value: 'Sensitive' } });

    await waitFor(() => {
      expect(mockGetTags).toHaveBeenCalledWith('Sensitive', 1, true);
    });

    fireEvent.mouseDown(input);

    await waitFor(() => {
      expect(screen.getByRole('listbox')).toBeInTheDocument();
    });

    expect(screen.getByText('Sensitive | Sensitive Data')).toBeInTheDocument();
  });

  it('should call onChange when a tag is selected', async () => {
    render(<TagSuggestion onChange={mockOnChange} />);

    const input = screen.getByRole('combobox');

    fireEvent.mouseDown(input);

    await waitFor(() => {
      expect(
        screen.getByTestId('tag-option-PersonalData.Personal')
      ).toBeInTheDocument();
    });

    fireEvent.click(screen.getByTestId('tag-option-PersonalData.Personal'));

    expect(mockOnChange).toHaveBeenCalled();

    const callArg = mockOnChange.mock.calls[0][0];

    expect(callArg).toHaveLength(1);
    expect(callArg[0].tagFQN).toBe('PersonalData.Personal');
  });

  it('should render supportingText (displayName) for options', async () => {
    render(<TagSuggestion onChange={mockOnChange} />);

    const input = screen.getByRole('combobox');

    fireEvent.mouseDown(input);

    await waitFor(() => {
      expect(screen.getByRole('listbox')).toBeInTheDocument();
    });

    expect(screen.getByText('Personal | Personal Data')).toBeInTheDocument();
    expect(
      screen.getByText('PII | Personally Identifiable Information')
    ).toBeInTheDocument();
  });

  it('replaces the options with the loading state until the search answers', async () => {
    render(<TagSuggestion onChange={mockOnChange} />);
    const input = screen.getByRole('combobox');
    fireEvent.mouseDown(input);

    expect(
      await screen.findByTestId('tag-option-PersonalData.Personal')
    ).toBeInTheDocument();

    let answerSearch: () => void = () => undefined;
    mockGetTags.mockReturnValueOnce(
      new Promise((resolve) => {
        answerSearch = () =>
          resolve({ data: [MOCK_TAG_OPTIONS[2]], paging: { total: 1 } });
      })
    );
    fireEvent.change(input, { target: { value: 'Sensitive' } });

    expect(screen.getByRole('status')).toBeInTheDocument();
    expect(
      screen.queryByTestId('tag-option-PersonalData.Personal')
    ).not.toBeInTheDocument();

    answerSearch();

    expect(
      await screen.findByText('Sensitive | Sensitive Data')
    ).toBeInTheDocument();
    expect(screen.queryByRole('status')).not.toBeInTheDocument();
  });

  it('should handle empty search results', async () => {
    mockGetTags.mockResolvedValue({
      data: [],
      paging: { total: 0 },
    });

    render(<TagSuggestion onChange={mockOnChange} />);

    const input = screen.getByRole('combobox');

    fireEvent.change(input, { target: { value: 'nonexistent' } });

    await waitFor(() => {
      expect(mockGetTags).toHaveBeenCalledWith('nonexistent', 1, true);
    });

    expect(screen.queryByRole('listbox')).not.toBeInTheDocument();
  });

  it('should handle API errors gracefully', async () => {
    mockGetTags.mockRejectedValue(new Error('API Error'));

    render(<TagSuggestion onChange={mockOnChange} />);

    const input = screen.getByRole('combobox');

    fireEvent.change(input, { target: { value: 'test' } });

    await waitFor(() => {
      expect(mockGetTags).toHaveBeenCalled();
    });

    expect(screen.queryByRole('listbox')).not.toBeInTheDocument();
  });

  it('should stamp source Classification on an inserted tag by default', async () => {
    render(<TagSuggestion onChange={mockOnChange} />);

    const input = screen.getByRole('combobox');

    fireEvent.mouseDown(input);

    await waitFor(() => {
      expect(
        screen.getByTestId('tag-option-PersonalData.Personal')
      ).toBeInTheDocument();
    });

    fireEvent.click(screen.getByTestId('tag-option-PersonalData.Personal'));

    expect(mockOnChange.mock.calls[0][0][0].source).toBe(
      TagSource.Classification
    );
  });

  describe('menu open on field vs label pointer-down', () => {
    it('force-opens the menu when the field itself is pressed', async () => {
      render(<TagSuggestion label="Tags" onChange={mockOnChange} />);

      fireEvent.pointerDown(screen.getByRole('combobox'));

      expect(mockEnsureComboboxMenuOpen).toHaveBeenCalledTimes(1);
    });

    it('does not force-open the menu when the label is pressed', async () => {
      render(<TagSuggestion label="Tags" onChange={mockOnChange} />);

      fireEvent.pointerDown(screen.getByText('Tags'));

      expect(mockEnsureComboboxMenuOpen).not.toHaveBeenCalled();
    });

    it('reopens the menu after a tag is inserted so a following Escape closes the menu, not the drawer', async () => {
      render(<TagSuggestion onChange={mockOnChange} />);

      fireEvent.mouseDown(screen.getByRole('combobox'));

      await waitFor(() => {
        expect(
          screen.getByTestId('tag-option-PersonalData.Personal')
        ).toBeInTheDocument();
      });

      fireEvent.click(screen.getByTestId('tag-option-PersonalData.Personal'));

      // mouseDown (not pointerDown) doesn't hit the field handler, so this call
      // comes from the insertion path re-opening the menu.
      expect(mockEnsureComboboxMenuOpen).toHaveBeenCalledTimes(1);
    });
  });

  describe('when tagType is Glossary', () => {
    it('should render the glossary term picker, not the flat autocomplete', () => {
      render(
        <TagSuggestion tagType={TagSource.Glossary} onChange={mockOnChange} />
      );

      expect(screen.getByTestId('glossary-term-picker')).toBeInTheDocument();
      expect(screen.queryByRole('combobox')).not.toBeInTheDocument();
      expect(mockFetchGlossaryList).not.toHaveBeenCalled();
      expect(mockGetTags).not.toHaveBeenCalled();
    });

    it('should hand the picker the current terms and the change handler', () => {
      const value = [
        { tagFQN: 'Business.Revenue', source: TagSource.Glossary },
      ] as TagLabel[];

      render(
        <TagSuggestion
          tagType={TagSource.Glossary}
          value={value}
          onChange={mockOnChange}
        />
      );

      expect(mockGlossaryTermPicker).toHaveBeenCalledWith(
        expect.objectContaining({ value, onChange: mockOnChange }),
        {}
      );
    });
  });
});
