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
import { Actions, JsonTree } from '@react-awesome-query-builder/ui';
import '@testing-library/jest-dom';
import {
  act,
  fireEvent,
  render,
  screen,
  waitFor,
} from '@testing-library/react';
import { DataContract } from '../../../generated/entity/data/dataContract';
import { ContractSemanticFormTab } from './ContractSemanticFormTab';

jest.mock('../../../utils/DataContract/DataContractSemanticRuleUtils', () => ({
  getSematicRuleFields: jest.fn(() => ({
    testField: {
      label: 'Test Field',
      type: 'text',
    },
  })),
}));

jest.mock('../../common/QueryBuilder/QueryBuilder', () => {
  const { useState } = jest.requireActual('react');

  return function MockQueryBuilder({
    onChange,
    onActionsReady,
    value,
    readonly,
    tree,
  }: {
    onChange?: (value: string, tree: JsonTree) => void;
    onActionsReady?: (actions: Actions) => void;
    value?: string;
    readonly?: boolean;
    tree?: JsonTree;
  }) {
    // The real builder loads its tree once on mount, so a stale tree on the
    // mounting render is what the user sees.
    const [mountedTree] = useState(() => JSON.stringify(tree));

    return (
      <div data-testid="query-builder-widget">
        <span>Query Builder Widget</span>
        <span>Value: {value}</span>
        <span>Readonly: {readonly ? 'true' : 'false'}</span>
        <span>Mounted tree: {mountedTree}</span>
        <button
          data-testid="mock-query-change"
          onClick={() => {
            onChange?.('{"and":[{"==":[{"var":"name"},"10"]}]}', {
              type: 'group',
              id: 'edited-tree',
            } as JsonTree);
            onActionsReady?.({ addRule: jest.fn() } as unknown as Actions);
          }}>
          Change Query
        </button>
      </div>
    );
  };
});

jest.mock('react-i18next', () => ({
  useTranslation: () => ({
    t: (key: string, options?: Record<string, unknown>) => {
      const translations: Record<string, string> = {
        'label.semantic-plural': 'Semantics',
        'message.semantics-description': 'Configure semantic rules',
        'label.add-entity': `Add ${options?.entity}`,
        'label.name': 'Name',
        'label.description': 'Description',
        'label.rule': 'Rule',
        'label.untitled': 'Untitled',
        'label.no-description': 'No description',
        'label.cancel': 'Cancel',
        'label.save': 'Save',
        'label.previous': 'Previous',
        'label.next': 'Next',
        'label.add-new-entity': `Add New ${options?.entity}`,
        'message.field-text-is-required': `${options?.fieldText} is required`,
      };

      return translations[key] || key;
    },
  }),
}));

const mockOnChange = jest.fn();
const mockOnNext = jest.fn();
const mockOnPrev = jest.fn();

const commonProps = {
  onChange: mockOnChange,
  onPrev: mockOnPrev,
  onNext: mockOnNext,
  buttonProps: {
    nextLabel: 'Custom Next',
    prevLabel: 'Custom Previous',
    isNextVisible: true,
  },
};

const mockInitialValues: Partial<DataContract> = {
  semantics: [
    {
      name: 'Test Semantic',
      description: 'Test Description',
      rule: 'test rule',
      enabled: true,
      jsonTree: '{"type": "group"}',
    },
  ] as unknown as DataContract['semantics'],
};

describe('ContractSemanticFormTab', () => {
  beforeEach(() => {
    jest.clearAllMocks();
  });

  describe('Basic Rendering', () => {
    it('should render the component with default props', () => {
      render(<ContractSemanticFormTab {...commonProps} />);

      expect(screen.getByText('Semantics')).toBeInTheDocument();
      expect(screen.getByText('Configure semantic rules')).toBeInTheDocument();
      expect(screen.getByTestId('add-semantic-button')).toBeInTheDocument();
    });

    it('should render with initial values', () => {
      render(
        <ContractSemanticFormTab
          initialValues={mockInitialValues}
          {...commonProps}
        />
      );

      expect(screen.getByDisplayValue('Test Semantic')).toBeInTheDocument();
      expect(screen.getByDisplayValue('Test Description')).toBeInTheDocument();
    });

    it('should render with custom labels', () => {
      render(<ContractSemanticFormTab {...commonProps} />);

      expect(screen.getByText('Custom Next')).toBeInTheDocument();
      expect(screen.getByText('Custom Previous')).toBeInTheDocument();
    });
  });

  describe('Semantic Rule Management', () => {
    it('should add new semantic rule when add button is clicked', async () => {
      render(<ContractSemanticFormTab {...commonProps} />);

      const addButton = screen.getByTestId('add-semantic-button');

      await act(async () => {
        fireEvent.click(addButton);
        fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
      });

      expect(screen.getByText('Untitled')).toBeInTheDocument();
    });

    it('should delete semantic rule when delete button is clicked', async () => {
      render(
        <ContractSemanticFormTab
          initialValues={mockInitialValues}
          {...commonProps}
        />
      );

      fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));

      const deleteButton = screen.getByTestId('delete-semantic-0');

      await act(async () => {
        fireEvent.click(deleteButton);
      });

      expect(mockOnChange).toHaveBeenCalledWith({ semantics: [] });
    });

    it('should enable editing when edit button is clicked', async () => {
      render(
        <ContractSemanticFormTab
          initialValues={mockInitialValues}
          {...commonProps}
        />
      );

      fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));

      const editButton = screen.getByTestId('edit-semantic-0');

      await act(async () => {
        fireEvent.click(editButton);
      });

      expect(screen.getByDisplayValue('Test Semantic')).toBeInTheDocument();
      expect(screen.getByDisplayValue('Test Description')).toBeInTheDocument();
    });
  });

  describe('Form Validation and Saving', () => {
    it('should validate required fields when saving', async () => {
      render(<ContractSemanticFormTab {...commonProps} />);

      const addButton = screen.getByTestId('add-semantic-button');

      await act(async () => {
        fireEvent.click(addButton);
      });

      const saveButton = screen.getByTestId('save-semantic-button');

      await act(async () => {
        fireEvent.click(saveButton);
      });

      expect(screen.getByText('Name')).toBeInTheDocument();
      expect(screen.getByText('Description')).toBeInTheDocument();
    });

    it('should save semantic rule with valid data', async () => {
      render(
        <ContractSemanticFormTab
          initialValues={mockInitialValues}
          {...commonProps}
        />
      );

      fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));

      const editButton = screen.getByTestId('edit-semantic-0');

      await act(async () => {
        fireEvent.click(editButton);
      });

      const nameInput = screen.getByDisplayValue('Test Semantic');

      await act(async () => {
        fireEvent.change(nameInput, { target: { value: 'Updated Semantic' } });
      });

      const saveButton = screen.getByTestId('save-semantic-button');

      await act(async () => {
        fireEvent.click(saveButton);
      });

      await waitFor(() => {
        expect(
          screen.queryByDisplayValue('Updated Semantic')
        ).not.toBeInTheDocument();
      });
    });

    it('should cancel editing when cancel button is clicked', async () => {
      render(
        <ContractSemanticFormTab
          initialValues={mockInitialValues}
          {...commonProps}
        />
      );

      fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));

      const editButton = screen.getByTestId('edit-semantic-0');

      await act(async () => {
        fireEvent.click(editButton);
      });

      const cancelButton = screen.getByText('Cancel');

      await act(async () => {
        fireEvent.click(cancelButton);
      });

      expect(
        screen.queryByDisplayValue('Test Semantic')
      ).not.toBeInTheDocument();
    });
  });

  describe('Cancel discards unsaved edits', () => {
    const twoSemantics: Partial<DataContract> = {
      semantics: [
        ...(mockInitialValues.semantics ?? []),
        {
          name: 'Second Semantic',
          description: 'Second Description',
          rule: 'second rule',
          enabled: true,
          jsonTree: '{"type": "group"}',
        },
      ] as unknown as DataContract['semantics'],
    };

    const lastEmittedSemantics = () =>
      mockOnChange.mock.calls[mockOnChange.mock.calls.length - 1][0].semantics;

    it('restores the name and re-emits the original values on Cancel', async () => {
      render(
        <ContractSemanticFormTab
          initialValues={mockInitialValues}
          {...commonProps}
        />
      );

      await act(async () => {
        fireEvent.change(screen.getByDisplayValue('Test Semantic'), {
          target: { value: 'Edited Semantic' },
        });
      });

      await waitFor(() =>
        expect(lastEmittedSemantics()[0].name).toBe('Edited Semantic')
      );

      await act(async () => {
        fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
      });

      expect(lastEmittedSemantics()).toEqual(mockInitialValues.semantics);
      expect(screen.getByText('Test Semantic')).toBeInTheDocument();
      expect(screen.queryByText('Edited Semantic')).not.toBeInTheDocument();
    });

    it('restores the rule changed in the query builder on Cancel', async () => {
      render(
        <ContractSemanticFormTab
          initialValues={mockInitialValues}
          {...commonProps}
        />
      );

      await act(async () => {
        fireEvent.click(screen.getByTestId('mock-query-change'));
      });

      await waitFor(() =>
        expect(lastEmittedSemantics()[0].rule).not.toBe('test rule')
      );

      await act(async () => {
        fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
      });

      expect(lastEmittedSemantics()[0]).toEqual(
        expect.objectContaining({
          rule: 'test rule',
          jsonTree: '{"type": "group"}',
        })
      );
      expect(screen.getByText('Value: test rule')).toBeInTheDocument();
      // The collapsed card's read-only builder must mount with the restored
      // tree, not the cancelled one.
      expect(
        screen.getByText('Mounted tree: {"type":"group"}')
      ).toBeInTheDocument();
    });

    it('does not emit on Cancel when nothing was edited', async () => {
      render(
        <ContractSemanticFormTab
          initialValues={mockInitialValues}
          {...commonProps}
        />
      );

      await act(async () => {
        fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
      });

      expect(mockOnChange).not.toHaveBeenCalled();
    });

    it('discards the open card edits when another card is opened', async () => {
      render(
        <ContractSemanticFormTab
          initialValues={twoSemantics}
          {...commonProps}
        />
      );

      await act(async () => {
        fireEvent.change(screen.getByDisplayValue('Test Semantic'), {
          target: { value: 'Edited Semantic' },
        });
      });

      await act(async () => {
        fireEvent.click(screen.getByTestId('edit-semantic-1'));
      });

      expect(lastEmittedSemantics()).toEqual(twoSemantics.semantics);
      expect(screen.getByText('Test Semantic')).toBeInTheDocument();
      expect(screen.getByDisplayValue('Second Semantic')).toBeInTheDocument();
    });

    it('keeps editing the same card when an earlier card is deleted', async () => {
      render(
        <ContractSemanticFormTab
          initialValues={twoSemantics}
          {...commonProps}
        />
      );

      fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));

      await act(async () => {
        fireEvent.click(screen.getByTestId('edit-semantic-1'));
      });

      await act(async () => {
        fireEvent.click(screen.getByTestId('delete-semantic-0'));
      });

      expect(screen.getByDisplayValue('Second Semantic')).toBeInTheDocument();

      await act(async () => {
        fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
      });

      expect(screen.getByText('Second Semantic')).toBeInTheDocument();
      expect(lastEmittedSemantics()).toEqual([twoSemantics.semantics?.[1]]);
    });
  });

  describe('Query Builder Integration', () => {
    it('should render the query builder in edit mode', async () => {
      render(
        <ContractSemanticFormTab
          initialValues={mockInitialValues}
          {...commonProps}
        />
      );

      fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));

      const editButton = screen.getByTestId('edit-semantic-0');

      await act(async () => {
        fireEvent.click(editButton);
      });

      expect(screen.getByTestId('query-builder-widget')).toBeInTheDocument();
      expect(screen.getByText('Readonly: false')).toBeInTheDocument();
    });

    it('should render the query builder in readonly mode', () => {
      render(
        <ContractSemanticFormTab
          initialValues={mockInitialValues}
          {...commonProps}
        />
      );

      fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));

      expect(screen.getByText('Readonly: true')).toBeInTheDocument();
    });

    it('should handle query builder changes', async () => {
      render(
        <ContractSemanticFormTab
          initialValues={mockInitialValues}
          {...commonProps}
        />
      );

      fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));

      const editButton = screen.getByTestId('edit-semantic-0');

      await act(async () => {
        fireEvent.click(editButton);
      });

      const changeButton = screen.getByTestId('mock-query-change');

      await act(async () => {
        fireEvent.click(changeButton);
      });

      expect(
        screen.getByText('Value: {"and":[{"==":[{"var":"name"},"10"]}]}')
      ).toBeInTheDocument();
    });

    it('should enable add rule button when query actions are available', async () => {
      render(
        <ContractSemanticFormTab
          initialValues={mockInitialValues}
          {...commonProps}
        />
      );

      fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));

      const editButton = screen.getByTestId('edit-semantic-0');

      await act(async () => {
        fireEvent.click(editButton);
      });

      const changeButton = screen.getByTestId('mock-query-change');

      await act(async () => {
        fireEvent.click(changeButton);
      });

      const addRuleButton = screen.getByText('Add New Rule');

      expect(addRuleButton).not.toBeDisabled();
    });
  });

  describe('Navigation', () => {
    it('should display navigation buttons', () => {
      render(<ContractSemanticFormTab {...commonProps} />);

      expect(screen.getByText('Custom Previous')).toBeInTheDocument();
      expect(screen.getByText('Custom Next')).toBeInTheDocument();
    });

    it('should call onNext when next button is clicked', () => {
      render(<ContractSemanticFormTab {...commonProps} />);

      const nextButton = screen.getByText('Custom Next');
      fireEvent.click(nextButton);

      expect(mockOnNext).toHaveBeenCalled();
    });

    it('should call onPrev when previous button is clicked', () => {
      render(<ContractSemanticFormTab {...commonProps} />);

      const prevButton = screen.getByText('Custom Previous');
      fireEvent.click(prevButton);

      expect(mockOnPrev).toHaveBeenCalled();
    });
  });

  describe('Switch Component', () => {
    it('should display enabled/disabled switch for each semantic rule', () => {
      render(
        <ContractSemanticFormTab
          initialValues={mockInitialValues}
          {...commonProps}
        />
      );
      fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));

      const switchElement = screen.getByRole('switch');

      expect(switchElement).toBeInTheDocument();
    });
  });

  describe('Error Handling', () => {
    it('keeps an invalid rule open and shows the errors', async () => {
      render(<ContractSemanticFormTab {...commonProps} />);

      await act(async () => {
        fireEvent.click(screen.getByTestId('save-semantic-button'));
      });

      expect(screen.getByTestId('save-semantic-button')).toBeInTheDocument();
      expect(await screen.findByText('Name is required')).toBeInTheDocument();
      expect(screen.getByText('Description is required')).toBeInTheDocument();
    });

    // A failed save must keep validating: fixing a field clears its error.
    it('clears an error once the field is fixed after a failed save', async () => {
      render(<ContractSemanticFormTab {...commonProps} />);

      await act(async () => {
        fireEvent.click(screen.getByTestId('save-semantic-button'));
      });

      expect(await screen.findByText('Name is required')).toBeInTheDocument();

      await act(async () => {
        fireEvent.change(screen.getByRole('textbox', { name: 'Name' }), {
          target: { value: 'Owner rule' },
        });
      });

      await waitFor(() =>
        expect(screen.queryByText('Name is required')).not.toBeInTheDocument()
      );

      expect(screen.getByText('Description is required')).toBeInTheDocument();
    });

    it('should handle empty initial values', () => {
      expect(() => {
        render(
          <ContractSemanticFormTab
            initialValues={{ semantics: [] }}
            {...commonProps}
          />
        );
      }).not.toThrow();
    });
  });

  describe('Accessibility', () => {
    it('should have proper button roles and attributes', () => {
      render(<ContractSemanticFormTab {...commonProps} />);

      const addButton = screen.getByTestId('add-semantic-button');

      expect(addButton).toHaveAttribute('type', 'button');

      const nextButton = screen.getByRole('button', { name: 'Custom Next' });

      expect(nextButton).toHaveAttribute('type', 'button');
    });
  });

  describe('Mount Emission (regression: save-gate false-enable)', () => {
    beforeEach(() => {
      jest.clearAllMocks();
    });

    const flushMount = () =>
      act(async () => {
        await Promise.resolve();
      });

    it('should not call onChange on mount when initialValues is undefined (create mode)', async () => {
      render(<ContractSemanticFormTab {...commonProps} />);

      await flushMount();

      expect(mockOnChange).not.toHaveBeenCalled();
    });

    it('should not call onChange on mount when initialValues.semantics is empty', async () => {
      render(
        <ContractSemanticFormTab
          initialValues={{ semantics: [] }}
          {...commonProps}
        />
      );

      await flushMount();

      expect(mockOnChange).not.toHaveBeenCalled();
    });

    it('should not call onChange on mount when initialValues.semantics is populated (edit mode)', async () => {
      render(
        <ContractSemanticFormTab
          initialValues={mockInitialValues}
          {...commonProps}
        />
      );

      // Wait for the seeded value to render — this guarantees the seeding
      // effect's setFieldsValue has flushed and Form.useWatch has re-resolved,
      // i.e. the mount emission (if present) would have already fired.
      await waitFor(() => {
        expect(screen.getByDisplayValue('Test Semantic')).toBeInTheDocument();
      });

      expect(mockOnChange).not.toHaveBeenCalled();
    });

    it('should not call onChange when re-seeding after initialValues changes without user interaction', async () => {
      const { rerender } = render(
        <ContractSemanticFormTab
          initialValues={mockInitialValues}
          {...commonProps}
        />
      );

      await waitFor(() => {
        expect(screen.getByDisplayValue('Test Semantic')).toBeInTheDocument();
      });

      const updatedInitialValues: Partial<DataContract> = {
        semantics: [
          {
            name: 'Updated Semantic',
            description: 'Updated Description',
            rule: 'another rule',
            enabled: true,
            jsonTree: '{"type": "group"}',
          },
        ] as unknown as DataContract['semantics'],
      };

      rerender(
        <ContractSemanticFormTab
          initialValues={updatedInitialValues}
          {...commonProps}
        />
      );

      // The re-seed updates the form, but should not emit onChange without
      // user interaction.
      await waitFor(() => {
        expect(
          screen.getByDisplayValue('Updated Semantic')
        ).toBeInTheDocument();
      });

      expect(mockOnChange).not.toHaveBeenCalled();
    });

    it('should call onChange after the user adds a semantic rule', async () => {
      render(<ContractSemanticFormTab {...commonProps} />);

      await flushMount();

      expect(mockOnChange).not.toHaveBeenCalled();

      // The add button is disabled while in the initial edit mode, so exit it.
      await act(async () => {
        fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
      });

      expect(mockOnChange).not.toHaveBeenCalled();

      const addButton = screen.getByTestId('add-semantic-button');

      await act(async () => {
        fireEvent.click(addButton);
      });

      await waitFor(() => {
        expect(mockOnChange).toHaveBeenCalledWith({
          semantics: expect.arrayContaining([
            expect.objectContaining({ enabled: true }),
          ]),
        });
      });
    });

    it('should call onChange after the user edits a field via the form (onValuesChange)', async () => {
      render(
        <ContractSemanticFormTab
          initialValues={mockInitialValues}
          {...commonProps}
        />
      );

      await waitFor(() => {
        expect(screen.getByDisplayValue('Test Semantic')).toBeInTheDocument();
      });

      expect(mockOnChange).not.toHaveBeenCalled();

      const nameInput = screen.getByDisplayValue('Test Semantic');

      await act(async () => {
        fireEvent.change(nameInput, { target: { value: 'Edited Semantic' } });
      });

      await waitFor(() => {
        expect(mockOnChange).toHaveBeenCalledWith({
          semantics: expect.arrayContaining([
            expect.objectContaining({ name: 'Edited Semantic' }),
          ]),
        });
      });
    });

    it('should call onChange after the user changes the query builder rule', async () => {
      render(
        <ContractSemanticFormTab
          initialValues={mockInitialValues}
          {...commonProps}
        />
      );

      fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));

      const editButton = screen.getByTestId('edit-semantic-0');

      await act(async () => {
        fireEvent.click(editButton);
      });

      expect(mockOnChange).not.toHaveBeenCalled();

      const changeButton = screen.getByTestId('mock-query-change');

      await act(async () => {
        fireEvent.click(changeButton);
      });

      await waitFor(() => {
        expect(mockOnChange).toHaveBeenCalledWith({
          semantics: expect.arrayContaining([
            expect.objectContaining({ jsonTree: expect.any(String) }),
          ]),
        });
      });
    });

    it('should call onChange after the user deletes a semantic rule', async () => {
      render(
        <ContractSemanticFormTab
          initialValues={mockInitialValues}
          {...commonProps}
        />
      );

      fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));

      await waitFor(() => {
        expect(screen.getByTestId('delete-semantic-0')).toBeInTheDocument();
      });

      expect(mockOnChange).not.toHaveBeenCalled();

      const deleteButton = screen.getByTestId('delete-semantic-0');

      await act(async () => {
        fireEvent.click(deleteButton);
      });

      expect(mockOnChange).toHaveBeenCalledWith({ semantics: [] });
    });
  });
});
