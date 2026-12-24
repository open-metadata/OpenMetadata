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
import {
  Button,
  ButtonUtility,
  Typography,
} from '@openmetadata/ui-core-components';
import { Edit01 } from '@openmetadata/ui-core-components/icons';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { EntityType } from '../../../enums/entity.enum';
import { ChangeSource } from '../../../generated/type/changeSummaryMap';
import { getEntityFeedLink } from '../../../utils/EntityPureUtils';
import { useGenericContext } from '../../Customization/GenericProvider/GenericContext';
import { useSuggestionsContext } from '../../Suggestions/SuggestionsProvider/SuggestionsProvider';
import {
  TaskRequestKind,
  TaskRequestMode,
} from '../../TaskRequestDrawer/TaskRequestDrawer.interface';
import Description from './Description';

const mockOnThreadLinkSelect = jest.fn();
const mockOpenTaskRequest = jest.fn();
const mockOnDescriptionUpdate = jest.fn();

jest.mock('../../TaskRequestDrawer/useTaskRequestDrawer', () => ({
  useTaskRequestDrawer: () => ({
    openTaskRequest: mockOpenTaskRequest,
    taskRequestDrawer: <div data-testid="task-request-drawer" />,
  }),
}));

jest.mock('@openmetadata/ui-core-components', () => ({
  Box: jest.fn().mockImplementation((props) => (
    <div className={props.className} data-testid={props['data-testid']}>
      {props.children}
    </div>
  )),
  Button: jest.fn().mockImplementation((props) => (
    <button
      data-testid={props['data-testid']}
      onClick={props.onPress ?? props.onClick}>
      {props.children}
    </button>
  )),
  ButtonUtility: jest
    .fn()
    .mockImplementation((props) => (
      <button
        aria-label={props.tooltip}
        data-testid={props['data-testid']}
        onClick={props.onClick}
      />
    )),
  Divider: jest.fn().mockImplementation(() => <hr />),
  Tooltip: jest.fn().mockImplementation((props) => props.children),
  Typography: jest
    .fn()
    .mockImplementation((props) => <span>{props.children}</span>),
}));

jest.mock('../../../hooks/useFqn', () => ({
  useFqn: jest.fn().mockReturnValue({ fqn: 'test.fqn' }),
}));

jest.mock('../../Customization/GenericProvider/GenericContext', () => ({
  useGenericContext: jest.fn(),
}));

jest.mock('../../Suggestions/SuggestionsProvider/SuggestionsProvider', () => ({
  useSuggestionsContext: jest.fn(),
}));

jest.mock('../RichTextEditor/RichTextEditorPreviewerV1', () =>
  jest
    .fn()
    .mockImplementation(
      ({ markdown, className, enableSeeMoreVariant, maxLength }) => (
        <div
          data-classname={className}
          data-max-length={maxLength}
          data-see-more={String(enableSeeMoreVariant)}
          data-testid="previewer">
          {markdown}
        </div>
      )
    )
);

jest.mock(
  '../../Modals/ModalWithMarkdownEditor/ModalWithMarkdownEditor',
  () => ({
    ModalWithMarkdownEditor: jest
      .fn()
      .mockImplementation(({ visible, onSave, onCancel }) =>
        visible ? (
          <div data-testid="edit-modal">
            <button
              aria-label="Save"
              data-testid="modal-save"
              onClick={() => onSave('Updated description')}
            />
            <button
              aria-label="Cancel"
              data-testid="modal-cancel"
              onClick={onCancel}
            />
          </div>
        ) : null
      ),
  })
);

jest.mock('./EntityAttachmentProvider/EntityAttachmentProvider', () => ({
  EntityAttachmentProvider: jest
    .fn()
    .mockImplementation(({ children }) => <div>{children}</div>),
}));

jest.mock('../DescriptionSourceBadge/DescriptionSourceBadge', () =>
  jest
    .fn()
    .mockImplementation(({ showBadge, changeSummaryEntry }) =>
      showBadge === false ? (
        <div
          data-changed-by={changeSummaryEntry?.changedBy}
          data-testid="authored-by-footer"
        />
      ) : null
    )
);

jest.mock('../../Suggestions/SuggestionsSlider/SuggestionsSlider', () =>
  jest.fn().mockImplementation(() => <div data-testid="suggestions-slider" />)
);

jest.mock('../../Suggestions/SuggestionsAlert/SuggestionsAlert', () =>
  jest.fn().mockImplementation(() => <div data-testid="suggestions-alert" />)
);

const mockUseGenericContext = useGenericContext as jest.Mock;
const mockUseSuggestionsContext = useSuggestionsContext as jest.Mock;

const defaultProps = {
  description: 'Sample description',
  entityType: EntityType.TABLE,
  entityName: 'test_table',
  hasEditAccess: true,
  onDescriptionUpdate: mockOnDescriptionUpdate,
};

describe('Description', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockUseGenericContext.mockReturnValue({
      isVersionView: false,
      changeSummary: {},
      onThreadLinkSelect: mockOnThreadLinkSelect,
    });
    mockUseSuggestionsContext.mockReturnValue({
      suggestions: [],
      selectedUserSuggestions: { description: [] },
    });
  });

  it('should render the description title, container and previewer', () => {
    render(<Description {...defaultProps} wrapInCard />);

    expect(
      screen.getByTestId('asset-description-container')
    ).toBeInTheDocument();
    expect(screen.getByText('label.description')).toBeInTheDocument();
    expect(screen.getByTestId('previewer')).toHaveTextContent(
      'Sample description'
    );
  });

  it('should preview the entity description up to the raised character limit', () => {
    render(<Description {...defaultProps} />);

    expect(screen.getByTestId('previewer')).toHaveAttribute(
      'data-max-length',
      '600'
    );
  });

  it('should render the container and previewer without the card wrapper', () => {
    render(<Description {...defaultProps} />);

    expect(
      screen.getByTestId('asset-description-container')
    ).toBeInTheDocument();
    expect(screen.getByTestId('previewer')).toHaveTextContent(
      'Sample description'
    );
  });

  it("should head the card like the rail's widget cards in the widget variant", () => {
    render(<Description {...defaultProps} wrapInCard headerVariant="widget" />);

    // The widget cards' ghost edit, named by its title, not the bordered button.
    const edit = screen.getByRole('button', { name: 'label.edit-entity' });

    expect(edit).toHaveAttribute('data-testid', 'edit-description');
    expect(ButtonUtility).toHaveBeenCalledWith(
      expect.objectContaining({
        'data-testid': 'edit-description',
        icon: Edit01,
      }),
      expect.anything()
    );
    expect(Button).not.toHaveBeenCalledWith(
      expect.objectContaining({ 'data-testid': 'edit-description' }),
      expect.anything()
    );
    expect(Typography).toHaveBeenCalledWith(
      expect.objectContaining({
        children: 'label.description',
        className: 'tw:whitespace-nowrap tw:text-quaternary',
      }),
      expect.anything()
    );
  });

  it('should show the edit button when edit access is granted', () => {
    render(<Description {...defaultProps} />);

    expect(screen.getByTestId('edit-description')).toBeInTheDocument();
  });

  it('should use the core Edit01 icon for the edit button', () => {
    render(<Description {...defaultProps} />);

    expect(ButtonUtility).toHaveBeenCalledWith(
      expect.objectContaining({
        'data-testid': 'edit-description',
        icon: Edit01,
      }),
      expect.anything()
    );
  });

  it('should hide the edit button when edit access is not granted', () => {
    render(<Description {...defaultProps} hasEditAccess={false} />);

    expect(screen.queryByTestId('edit-description')).not.toBeInTheDocument();
  });

  it('should hide the edit button when read only', () => {
    render(<Description {...defaultProps} isReadOnly />);

    expect(screen.queryByTestId('edit-description')).not.toBeInTheDocument();
  });

  it('should hide the edit button in version view', () => {
    mockUseGenericContext.mockReturnValue({
      isVersionView: true,
      changeSummary: {},
      onThreadLinkSelect: mockOnThreadLinkSelect,
    });

    render(<Description {...defaultProps} />);

    expect(screen.queryByTestId('edit-description')).not.toBeInTheDocument();
  });

  it('should hide all action buttons when showActions is false', () => {
    render(<Description {...defaultProps} showActions={false} />);

    expect(screen.queryByTestId('edit-description')).not.toBeInTheDocument();
    expect(screen.queryByTestId('description-thread')).not.toBeInTheDocument();
    expect(screen.queryByTestId('request-description')).not.toBeInTheDocument();
  });

  it('should render the comment thread button by default', () => {
    render(<Description {...defaultProps} />);

    expect(screen.getByTestId('description-thread')).toBeInTheDocument();
  });

  it('should hide the comment thread button when showCommentsIcon is false', () => {
    render(<Description {...defaultProps} showCommentsIcon={false} />);

    expect(screen.queryByTestId('description-thread')).not.toBeInTheDocument();
    expect(screen.getByTestId('edit-description')).toBeInTheDocument();
  });

  it('should call onThreadLinkSelect with the description link on thread click', () => {
    render(<Description {...defaultProps} />);

    fireEvent.click(screen.getByTestId('description-thread'));

    expect(mockOnThreadLinkSelect).toHaveBeenCalledWith(
      expect.stringContaining('description')
    );
  });

  it('should open the editor modal when the edit button is clicked', async () => {
    render(<Description {...defaultProps} />);

    expect(screen.queryByTestId('edit-modal')).not.toBeInTheDocument();

    fireEvent.click(screen.getByTestId('edit-description'));

    expect(await screen.findByTestId('edit-modal')).toBeInTheDocument();
  });

  it('should call onDescriptionUpdate and close the modal on save', async () => {
    render(<Description {...defaultProps} />);

    fireEvent.click(screen.getByTestId('edit-description'));
    fireEvent.click(await screen.findByTestId('modal-save'));

    await waitFor(() =>
      expect(mockOnDescriptionUpdate).toHaveBeenCalledWith(
        'Updated description'
      )
    );
    await waitFor(() =>
      expect(screen.queryByTestId('edit-modal')).not.toBeInTheDocument()
    );
  });

  it('should close the modal on cancel without calling onDescriptionUpdate', async () => {
    render(<Description {...defaultProps} />);

    fireEvent.click(screen.getByTestId('edit-description'));
    fireEvent.click(await screen.findByTestId('modal-cancel'));

    expect(screen.queryByTestId('edit-modal')).not.toBeInTheDocument();
    expect(mockOnDescriptionUpdate).not.toHaveBeenCalled();
  });

  it('should open the update description drawer when a description exists', () => {
    render(<Description {...defaultProps} />);

    fireEvent.click(screen.getByTestId('request-description'));

    expect(mockOpenTaskRequest).toHaveBeenCalledWith({
      kind: TaskRequestKind.Description,
      mode: TaskRequestMode.Update,
      entityType: EntityType.TABLE,
      entityFqn: 'test.fqn',
    });
  });

  it('should open the request description drawer when description is empty', () => {
    render(<Description {...defaultProps} description="" />);

    fireEvent.click(screen.getByTestId('request-description'));

    expect(mockOpenTaskRequest).toHaveBeenCalledWith({
      kind: TaskRequestKind.Description,
      mode: TaskRequestMode.Request,
      entityType: EntityType.TABLE,
      entityFqn: 'test.fqn',
    });
  });

  it('should render the task request drawer slot', () => {
    render(<Description {...defaultProps} />);

    expect(screen.getByTestId('task-request-drawer')).toBeInTheDocument();
  });

  it('should not render the request-description button for non task entities', () => {
    render(<Description {...defaultProps} entityType={EntityType.DOMAIN} />);

    expect(screen.queryByTestId('request-description')).not.toBeInTheDocument();
  });

  it('should render the suggestion alert instead of the previewer when a suggestion is active', async () => {
    const entityLinkWithoutField = getEntityFeedLink(
      EntityType.TABLE,
      'test.fqn'
    );
    mockUseSuggestionsContext.mockReturnValue({
      suggestions: [],
      selectedUserSuggestions: {
        description: [{ entityLink: entityLinkWithoutField }],
      },
    });

    render(<Description {...defaultProps} />);

    expect(await screen.findByTestId('suggestions-alert')).toBeInTheDocument();
    expect(screen.queryByTestId('previewer')).not.toBeInTheDocument();
  });

  it('should render the suggestions slider when suggestions exist and showSuggestions is true', () => {
    mockUseSuggestionsContext.mockReturnValue({
      suggestions: [{ id: '1' }],
      selectedUserSuggestions: { description: [] },
    });

    render(<Description {...defaultProps} showSuggestions />);

    expect(screen.getByTestId('suggestions-slider')).toBeInTheDocument();
  });

  it('should render the authored-by footer when change metadata is present', () => {
    mockUseGenericContext.mockReturnValue({
      isVersionView: false,
      type: EntityType.TABLE,
      changeSummary: {
        description: {
          changeSource: ChangeSource.Manual,
          changedBy: 'teddy',
          changedAt: 1700000000000,
        },
      },
      onThreadLinkSelect: mockOnThreadLinkSelect,
    });

    render(<Description {...defaultProps} />);

    expect(screen.getByTestId('authored-by-footer')).toBeInTheDocument();
  });

  it('should not inherit the page-level change summary when entityType differs from the context entity', () => {
    // Regression test for #32256: a Query rendered on a Table page must not pick up the
    // table's description-provenance from the GenericProvider context.
    mockUseGenericContext.mockReturnValue({
      isVersionView: false,
      type: EntityType.TABLE,
      changeSummary: {
        description: {
          changeSource: ChangeSource.Suggested,
          changedBy: 'admin',
          changedAt: 1700000000000,
        },
      },
      onThreadLinkSelect: mockOnThreadLinkSelect,
    });

    render(<Description {...defaultProps} entityType={EntityType.QUERY} />);

    expect(screen.queryByTestId('authored-by-footer')).not.toBeInTheDocument();
  });

  it('should not render the authored-by footer when change metadata is absent', () => {
    render(<Description {...defaultProps} />);

    expect(screen.queryByTestId('authored-by-footer')).not.toBeInTheDocument();
  });

  it('should render the authored-by footer from the explicit changeSummaryEntry prop', () => {
    render(
      <Description
        {...defaultProps}
        changeSummaryEntry={{
          changeSource: ChangeSource.Manual,
          changedBy: 'prop-author',
          changedAt: 1783100000000,
        }}
      />
    );

    expect(screen.getByTestId('authored-by-footer')).toHaveAttribute(
      'data-changed-by',
      'prop-author'
    );
  });

  it('should prefer the explicit changeSummaryEntry prop over the provider change summary', () => {
    mockUseGenericContext.mockReturnValue({
      isVersionView: false,
      changeSummary: {
        description: {
          changeSource: ChangeSource.Manual,
          changedBy: 'context-author',
          changedAt: 1700000000000,
        },
      },
      onThreadLinkSelect: mockOnThreadLinkSelect,
    });

    render(
      <Description
        {...defaultProps}
        changeSummaryEntry={{
          changeSource: ChangeSource.Manual,
          changedBy: 'prop-author',
          changedAt: 1783100000000,
        }}
      />
    );

    expect(screen.getByTestId('authored-by-footer')).toHaveAttribute(
      'data-changed-by',
      'prop-author'
    );
  });

  it('should pass the truncation class to the previewer when reduceDescription is set', () => {
    render(<Description {...defaultProps} reduceDescription />);

    expect(screen.getByTestId('previewer')).toHaveAttribute(
      'data-classname',
      'max-two-lines'
    );
  });

  it('should disable the see-more variant on the previewer when removeBlur is set', () => {
    render(<Description {...defaultProps} removeBlur />);

    expect(screen.getByTestId('previewer')).toHaveAttribute(
      'data-see-more',
      'false'
    );
  });
});
