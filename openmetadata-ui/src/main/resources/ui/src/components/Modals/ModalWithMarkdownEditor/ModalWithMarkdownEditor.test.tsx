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

import { fireEvent, getByTestId, render, screen } from '@testing-library/react';
import { forwardRef, useImperativeHandle } from 'react';
import ReactDOM from 'react-dom';
import { EntityType } from '../../../enums/entity.enum';
import {
  DescriptionDraftActionProps,
  DescriptionDraftTarget,
  EXTENSION_POINTS,
} from '../../../utils/ExtensionPointTypes';
import { ModalWithMarkdownEditor } from './ModalWithMarkdownEditor';

const mockOnSave = jest.fn();
const mockOnCancel = jest.fn();
const mockValue = 'Test value';
const mockSetEditorContent = jest.fn();
const mockGetContributions = jest.fn();

jest.mock('../../common/RichTextEditor/RichTextEditor', () =>
  forwardRef(({ initialValue }: { initialValue: string }, ref) => {
    useImperativeHandle(ref, () => ({
      getEditorContent: () => initialValue,
      setEditorContent: mockSetEditorContent,
      clearEditorContent: jest.fn(),
    }));

    return <div>{initialValue}MarkdownWithPreview component</div>;
  })
);

jest.mock(
  '../../Settings/Applications/ApplicationsProvider/ApplicationsProvider',
  () => ({
    useApplicationsProvider: () => ({
      extensionRegistry: { getContributions: mockGetContributions },
    }),
  })
);

const DraftAction = ({
  target,
  currentDescription,
  onDraft,
}: DescriptionDraftActionProps) => (
  <button
    data-testid="draft-action"
    type="button"
    onClick={() => onDraft(`Draft for ${target.fieldFqn}`)}>
    {currentDescription.trim() || 'no description'}
  </button>
);

const COLUMN_TARGET: DescriptionDraftTarget = {
  entityType: EntityType.TABLE,
  entityFqn: 'sample.db.schema.orders',
  fieldFqn: 'sample.db.schema.orders.amount',
};

const renderModal = (draftTarget?: DescriptionDraftTarget) =>
  render(
    <ModalWithMarkdownEditor
      visible
      draftTarget={draftTarget}
      header="Test"
      placeholder="Test placeholder"
      value={mockValue}
      onCancel={mockOnCancel}
      onSave={mockOnSave}
    />
  );

describe('Test ModalWithMarkdownEditor Component', () => {
  beforeAll(() => {
    ReactDOM.createPortal = jest.fn().mockImplementation((element, _node) => {
      return element;
    });
  });

  it('Component should render', () => {
    const { container } = render(
      <ModalWithMarkdownEditor
        visible
        header="Test"
        placeholder="Test placeholder"
        value={mockValue}
        onCancel={mockOnCancel}
        onSave={mockOnSave}
      />
    );
    const editor = getByTestId(container, 'markdown-editor');

    expect(editor).toBeInTheDocument();
  });

  it('Component should have same header as provided', () => {
    const { container } = render(
      <ModalWithMarkdownEditor
        visible
        header="Test"
        placeholder="Test placeholder"
        value={mockValue}
        onCancel={mockOnCancel}
        onSave={mockOnSave}
      />
    );
    const header = getByTestId(container, 'header');

    expect(header.textContent).toBe('Test');
  });

  it('on click of cancel button, onCancel callback should call', () => {
    const { container } = render(
      <ModalWithMarkdownEditor
        visible
        header="Test"
        placeholder="Test placeholder"
        value={mockValue}
        onCancel={mockOnCancel}
        onSave={mockOnSave}
      />
    );
    const cancel = getByTestId(container, 'cancel');

    fireEvent.click(cancel);

    expect(mockOnCancel).toHaveBeenCalledTimes(1);
  });

  it('writes the draft for the target into the editor', () => {
    mockGetContributions.mockReturnValue([
      { key: 'draft', component: DraftAction },
    ]);
    renderModal(COLUMN_TARGET);

    const action = screen.getByTestId('draft-action');

    expect(action).toHaveTextContent(mockValue);

    fireEvent.click(action);

    expect(mockSetEditorContent).toHaveBeenCalledWith(
      'Draft for sample.db.schema.orders.amount'
    );
  });

  it('gives the draft action an empty description when the field has none', () => {
    mockGetContributions.mockReturnValue([
      { key: 'draft', component: DraftAction },
    ]);
    render(
      <ModalWithMarkdownEditor
        visible
        draftTarget={COLUMN_TARGET}
        header="Test"
        placeholder="Test placeholder"
      />
    );

    expect(screen.getByTestId('draft-action')).toHaveTextContent(
      'no description'
    );
  });

  it.each([
    ['no draft target', undefined],
    ['a target without an entity', { ...COLUMN_TARGET, entityFqn: '' }],
  ])('shows no draft action for %s', (_, draftTarget) => {
    mockGetContributions.mockReturnValue([
      { key: 'draft', component: DraftAction },
    ]);
    renderModal(draftTarget);

    expect(screen.queryByTestId('draft-action')).not.toBeInTheDocument();
  });

  it('shows no draft action when none is supplied', () => {
    mockGetContributions.mockReturnValue([]);
    renderModal(COLUMN_TARGET);

    expect(mockGetContributions).toHaveBeenCalledWith(
      EXTENSION_POINTS.DESCRIPTION_DRAFT_ACTIONS
    );
    expect(screen.queryByTestId('draft-action')).not.toBeInTheDocument();
  });
});
