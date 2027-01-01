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
import { QueryClient } from '@tanstack/react-query';
import { act, fireEvent, screen } from '@testing-library/react';
import { forwardRef, useImperativeHandle, useRef } from 'react';
import { EntityField } from '../../constants/Feeds.constants';
import { EntityType } from '../../enums/entity.enum';
import { TagLabel, TagSource } from '../../generated/type/tagLabel';
import { Option } from '../../pages/TasksPage/TasksPage.interface';
import {
  createTask,
  TaskCategory,
  TaskEntityType,
  TaskPriority,
} from '../../rest/tasksAPI';
import { renderWithQueryClient } from '../../test/unit/test-utils';
import { DescriptionDraftActionProps } from '../../utils/ExtensionPointTypes';
import { getEntityTaskCountsQueryKey } from '../../utils/FeedUtilsPure';
import { getResolvedTaskFormSchema } from '../../utils/TaskFormSchemaUtils';
import { showErrorToast, showSuccessToast } from '../../utils/ToastUtils';
import TaskRequestDrawer from './TaskRequestDrawer';
import {
  TaskRequestKind,
  TaskRequestMode,
  TaskRequestTarget,
} from './TaskRequestDrawer.interface';

const PII = { tagFQN: 'PII.Sensitive', source: TagSource.Classification };
const TIER = { tagFQN: 'Tier.Tier1', source: TagSource.Classification };
const PERSONAL = {
  tagFQN: 'PersonalData.Personal',
  source: TagSource.Classification,
};

const mockTable = {
  id: 'table-id',
  name: 'dim_customer',
  fullyQualifiedName: 'sample_data.ecommerce_db.shopify.dim_customer',
  description: 'Customer table',
  owners: [
    { id: 'owner-id', type: 'user', name: 'aaron', displayName: 'Aaron' },
    { id: 'me', type: 'user', name: 'admin', displayName: 'Admin' },
  ],
  columns: [
    {
      name: 'customer_id',
      fullyQualifiedName:
        'sample_data.ecommerce_db.shopify.dim_customer.customer_id',
      description: 'Customer key',
      tags: [PII, TIER],
    },
  ],
};

jest.mock('../../utils/TaskEntityFetchUtils', () => ({
  fetchEntityDetail: jest.fn(
    (_type: string, _fqn: string, setEntityData: (data: unknown) => void) =>
      setEntityData(mockTable)
  ),
  getBreadCrumbList: jest.fn().mockReturnValue([{ name: 'dim_customer' }]),
}));

jest.mock('../../utils/TaskFormSchemaUtils', () => ({
  ...jest.requireActual('../../utils/TaskFormSchemaUtils'),
  getResolvedTaskFormSchema: jest.fn((taskType: string) =>
    Promise.resolve({
      name: taskType,
      taskType,
      formSchema: {
        properties: {
          fieldPath: { type: 'string' },
          source: { type: 'string', default: 'User' },
        },
      },
      uiSchema: { source: { 'ui:widget': 'hidden' } },
    })
  ),
}));

jest.mock('../../rest/tasksAPI', () => ({
  ...jest.requireActual('../../rest/tasksAPI'),
  createTask: jest.fn().mockResolvedValue({}),
}));

jest.mock('../../hooks/useApplicationStore', () => ({
  useApplicationStore: jest.fn(() => ({ currentUser: { id: 'me' } })),
}));

jest.mock('../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
  showSuccessToast: jest.fn(),
}));

jest.mock('../../utils/TaskAssigneeUtils', () => ({
  fetchOptions: jest.fn(),
}));

jest.mock('../../utils/EntityIconUtils', () => ({
  getEntityIcon: jest.fn(() => null),
}));

const mockGetContributions = jest.fn();

jest.mock(
  '../Settings/Applications/ApplicationsProvider/ApplicationsProvider',
  () => ({
    useApplicationsProvider: () => ({
      extensionRegistry: { getContributions: mockGetContributions },
    }),
  })
);

jest.mock('../common/RichTextEditor/RichTextEditor', () =>
  forwardRef(
    (
      {
        initialValue,
        onTextChange,
      }: {
        initialValue: string;
        onTextChange: (value: string) => void;
      },
      ref
    ) => {
      const textareaRef = useRef<HTMLTextAreaElement>(null);
      useImperativeHandle(ref, () => ({
        getEditorContent: () => textareaRef.current?.value ?? '',
        setEditorContent: (content: string) => {
          if (textareaRef.current) {
            textareaRef.current.value = content;
          }
        },
        clearEditorContent: jest.fn(),
      }));

      return (
        <textarea
          data-testid="description-editor"
          defaultValue={initialValue}
          ref={textareaRef}
          onChange={(event) => onTextChange(event.target.value)}
        />
      );
    }
  )
);

const DraftAction = ({
  target,
  currentDescription,
  onDraft,
}: DescriptionDraftActionProps) => (
  <button
    data-testid="draft-action"
    type="button"
    onClick={() =>
      onDraft(`Drafted ${currentDescription} for ${target.fieldFqn}`)
    }>
    {target.entityFqn}
  </button>
);

jest.mock('../common/RichTextEditor/RichTextEditorPreviewerV1', () =>
  jest.fn(({ markdown }: { markdown: string }) => (
    <div data-testid="previewer">{markdown}</div>
  ))
);

jest.mock('../../pages/TasksPage/shared/Assignees', () =>
  jest.fn(
    ({
      value,
      onChange,
    }: {
      value: Option[];
      onChange: (values: Option[]) => void;
    }) => (
      <div>
        {value.map((option) => (
          <span data-testid="selected-assignee" key={option.value}>
            {option.name}
          </span>
        ))}
        <button
          data-testid="clear-assignees"
          type="button"
          onClick={() => onChange([])}
        />
      </div>
    )
  )
);

jest.mock('../common/ClassificationTagPicker/ClassificationTagPicker', () =>
  jest.fn(
    ({
      value,
      onChange,
    }: {
      value: TagLabel[];
      onChange: (tags: TagLabel[]) => void;
    }) => (
      <div>
        {value.map((tag) => (
          <span data-testid="picked-tag" key={tag.tagFQN}>
            {tag.tagFQN}
          </span>
        ))}
        <button
          data-testid="swap-tags"
          type="button"
          onClick={() =>
            onChange([
              {
                tagFQN: 'PersonalData.Personal',
                source: TagSource.Classification,
              } as TagLabel,
            ])
          }
        />
      </div>
    )
  )
);

jest.mock('../../pages/TasksPage/shared/TaskPayloadSchemaFields', () => () => (
  <div data-testid="payload-schema-fields" />
));

const columnTarget: TaskRequestTarget = {
  kind: TaskRequestKind.Description,
  mode: TaskRequestMode.Update,
  entityType: EntityType.TABLE,
  entityFqn: 'sample_data.ecommerce_db.shopify.dim_customer',
  field: EntityField.COLUMNS,
  value: 'customer_id',
};

const tagsTarget: TaskRequestTarget = {
  ...columnTarget,
  kind: TaskRequestKind.Tags,
};

const READY_TEST_ID: Record<TaskRequestKind, string> = {
  [TaskRequestKind.Description]: 'description-editor',
  [TaskRequestKind.Tags]: 'tags-field',
};

const taskCountsKey = getEntityTaskCountsQueryKey(
  'sample_data.ecommerce_db.shopify.dim_customer'
);

const renderDrawer = async (
  target: TaskRequestTarget = columnTarget,
  onClose = jest.fn()
) => {
  const { queryClient } = renderWithQueryClient(
    <TaskRequestDrawer open target={target} onClose={onClose} />
  );
  queryClient.setQueryDefaults(taskCountsKey, { gcTime: Infinity });
  queryClient.setQueryData(taskCountsKey, {
    openTaskCount: 0,
    closedTaskCount: 0,
    totalTasksCount: 0,
  });
  await screen.findByTestId(READY_TEST_ID[target.kind]);

  return { onClose, queryClient };
};

const areTaskCountsInvalidated = (queryClient: QueryClient) =>
  queryClient.getQueryState(taskCountsKey)?.isInvalidated;

const submit = async () => {
  await act(async () => {
    fireEvent.click(screen.getByTestId('submit-task-request'));
  });
};

const typeDescription = async (value: string) => {
  await act(async () => {
    fireEvent.change(screen.getByTestId('description-editor'), {
      target: { value },
    });
  });
};

describe('TaskRequestDrawer', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockGetContributions.mockReturnValue([]);
  });

  it('prefills an update with the current description and the owners except the current user', async () => {
    await renderDrawer();

    expect(screen.getByTestId('task-target-name')).toHaveTextContent(
      'customer_id'
    );
    expect(screen.getByTestId('current-description')).toHaveTextContent(
      'Customer key'
    );
    expect(screen.getByTestId('description-editor')).toHaveValue(
      'Customer key'
    );
    expect(
      screen.getAllByTestId('selected-assignee').map((el) => el.textContent)
    ).toEqual(['aaron']);
    expect(
      screen.getByText('message.task-update-description-hint')
    ).toBeInTheDocument();
    expect(screen.getByTestId('task-preview-name')).toHaveTextContent(
      'Update description for table dim_customer columns/customer_id'
    );
    expect(
      screen.queryByTestId('payload-schema-fields')
    ).not.toBeInTheDocument();
  });

  it('blocks an update that does not change the description', async () => {
    const { onClose } = await renderDrawer();

    await submit();

    expect(
      await screen.findByText('message.task-description-unchanged-error')
    ).toBeInTheDocument();
    expect(createTask).not.toHaveBeenCalled();
    expect(onClose).not.toHaveBeenCalled();
  });

  it('requires at least one assignee', async () => {
    await renderDrawer();
    await typeDescription('Unique customer key');

    await act(async () => {
      fireEvent.click(screen.getByTestId('clear-assignees'));
    });
    await submit();

    expect(
      await screen.findByText('message.field-text-is-required')
    ).toBeInTheDocument();
    expect(createTask).not.toHaveBeenCalled();
  });

  it('creates the update task with the schema payload and closes', async () => {
    const { onClose, queryClient } = await renderDrawer();
    await typeDescription('Unique customer key');

    expect(screen.getByTestId('words-added')).toHaveTextContent('+2');
    expect(screen.getByTestId('words-removed')).toHaveTextContent('−1');

    await submit();

    expect(createTask).toHaveBeenCalledWith({
      name: 'Update description for table dim_customer columns/customer_id',
      category: TaskCategory.MetadataUpdate,
      type: TaskEntityType.DescriptionUpdate,
      priority: TaskPriority.Medium,
      about: '<#E::table::sample_data.ecommerce_db.shopify.dim_customer>',
      assignees: ['aaron'],
      payload: {
        source: 'User',
        fieldPath: 'columns.customer_id.description',
        currentDescription: 'Customer key',
        newDescription: 'Unique customer key',
      },
    });
    expect(showSuccessToast).toHaveBeenCalled();
    expect(onClose).toHaveBeenCalledTimes(1);
    expect(areTaskCountsInvalidated(queryClient)).toBe(true);
  });

  it('fills the new description from the draft action for the column', async () => {
    mockGetContributions.mockReturnValue([
      { key: 'draft', component: DraftAction },
    ]);
    await renderDrawer();

    expect(screen.getByTestId('draft-action')).toHaveTextContent(
      'sample_data.ecommerce_db.shopify.dim_customer'
    );

    await act(async () => {
      fireEvent.click(screen.getByTestId('draft-action'));
    });
    await submit();

    expect(createTask).toHaveBeenCalledWith(
      expect.objectContaining({
        payload: expect.objectContaining({
          newDescription:
            'Drafted Customer key for sample_data.ecommerce_db.shopify.dim_customer.customer_id',
        }),
      })
    );
  });

  it('shows no draft action when none is supplied', async () => {
    await renderDrawer();

    expect(screen.queryByTestId('draft-action')).not.toBeInTheDocument();
  });

  it('shows the word diff under Changes', async () => {
    await renderDrawer();
    await typeDescription('Unique customer key');

    await act(async () => {
      fireEvent.click(screen.getByTestId('description-changes-tab'));
    });

    expect(screen.getByTestId('diff-added')).toHaveTextContent('Unique');
    expect(screen.getByTestId('diff-removed')).toHaveTextContent('Customer');
  });

  it('sends a description request without a suggestion', async () => {
    await renderDrawer({
      ...columnTarget,
      mode: TaskRequestMode.Request,
      field: undefined,
      value: undefined,
    });

    expect(screen.queryByTestId('current-description')).not.toBeInTheDocument();
    expect(
      screen.queryByTestId('description-changes-tab')
    ).not.toBeInTheDocument();
    expect(screen.getByTestId('description-editor')).toHaveValue('');

    await submit();

    expect(createTask).toHaveBeenCalledWith(
      expect.objectContaining({
        name: 'Request description for table dim_customer',
        payload: {
          source: 'User',
          fieldPath: 'description',
          currentDescription: 'Customer table',
          newDescription: '',
        },
      })
    );
  });

  it('keeps the drawer open when the task cannot be created', async () => {
    (createTask as jest.Mock).mockRejectedValueOnce(new Error('failed'));
    const { onClose, queryClient } = await renderDrawer();
    await typeDescription('Unique customer key');

    await submit();

    expect(showErrorToast).toHaveBeenCalled();
    expect(onClose).not.toHaveBeenCalled();
    expect(screen.getByTestId('task-request-drawer')).toBeInTheDocument();
    expect(areTaskCountsInvalidated(queryClient)).toBe(false);
  });

  describe('tags', () => {
    it('prefills an update with the current tags and offers only the editable ones', async () => {
      await renderDrawer(tagsTarget);

      expect(getResolvedTaskFormSchema).toHaveBeenCalledWith(
        TaskEntityType.TagUpdate,
        TaskCategory.MetadataUpdate
      );
      expect(screen.getByTestId('current-tags')).toHaveTextContent(
        'PII.Sensitive'
      );
      expect(screen.getByTestId('current-tags')).toHaveTextContent(
        'Tier.Tier1'
      );
      expect(
        screen.getAllByTestId('picked-tag').map((el) => el.textContent)
      ).toEqual(['PII.Sensitive']);
      expect(
        screen.getByText('message.task-update-tags-hint')
      ).toBeInTheDocument();
      expect(screen.getByTestId('task-preview-name')).toHaveTextContent(
        'Update tags for table dim_customer columns/customer_id'
      );
    });

    it('blocks an update that does not change the tags', async () => {
      const { onClose } = await renderDrawer(tagsTarget);

      await submit();

      expect(
        await screen.findByText('message.task-tags-unchanged-error')
      ).toBeInTheDocument();
      expect(createTask).not.toHaveBeenCalled();
      expect(onClose).not.toHaveBeenCalled();
    });

    it('proposes the changed tag set, keeps the tier, and shows the changes', async () => {
      const { onClose, queryClient } = await renderDrawer(tagsTarget);

      await act(async () => {
        fireEvent.click(screen.getByTestId('swap-tags'));
      });

      expect(screen.getByTestId('tags-added')).toHaveTextContent('+1');
      expect(screen.getByTestId('tags-removed')).toHaveTextContent('−1');

      await act(async () => {
        fireEvent.click(screen.getByTestId('tags-changes-tab'));
      });

      expect(screen.getByTestId('tags-diff-added')).toHaveTextContent(
        'PersonalData.Personal'
      );
      expect(screen.getByTestId('tags-diff-removed')).toHaveTextContent(
        'PII.Sensitive'
      );

      await submit();

      expect(createTask).toHaveBeenCalledWith({
        name: 'Update tags for table dim_customer columns/customer_id',
        category: TaskCategory.MetadataUpdate,
        type: TaskEntityType.TagUpdate,
        priority: TaskPriority.Medium,
        about: '<#E::table::sample_data.ecommerce_db.shopify.dim_customer>',
        assignees: ['aaron'],
        payload: {
          source: 'User',
          fieldPath: 'columns.customer_id.tags',
          currentTags: [PII, TIER],
          tagsToAdd: [PERSONAL],
          tagsToRemove: [PII],
          operation: 'Replace',
        },
      });
      expect(onClose).toHaveBeenCalledTimes(1);
      expect(areTaskCountsInvalidated(queryClient)).toBe(true);
    });

    it('sends a tag request for the asset from no current tags', async () => {
      await renderDrawer({
        ...tagsTarget,
        mode: TaskRequestMode.Request,
        field: undefined,
        value: undefined,
      });

      expect(screen.queryByTestId('current-tags')).not.toBeInTheDocument();
      expect(screen.queryByTestId('tags-changes-tab')).not.toBeInTheDocument();
      expect(screen.queryByTestId('picked-tag')).not.toBeInTheDocument();

      await act(async () => {
        fireEvent.click(screen.getByTestId('swap-tags'));
      });
      await submit();

      expect(createTask).toHaveBeenCalledWith(
        expect.objectContaining({
          name: 'Request tags for table dim_customer',
          type: TaskEntityType.TagUpdate,
          payload: {
            source: 'User',
            fieldPath: 'tags',
            currentTags: [],
            tagsToAdd: [PERSONAL],
            tagsToRemove: [],
            operation: 'Add',
          },
        })
      );
    });
  });
});
