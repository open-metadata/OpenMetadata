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
import { act, fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { MOCK_TASK_ASSIGNEE } from '../../../mocks/Task.mock';
import { createTask } from '../../../rest/tasksAPI';
import i18n from '../../../utils/i18next/LocalUtil';
import UpdateTag from './UpdateTagPage';

const mockNavigate = jest.fn();
const mockSuggestedTag = {
  tagFQN: 'PII.Sensitive',
  name: 'Sensitive',
  description:
    'PII which if lost, compromised, or disclosed without authorization, could result in substantial harm, embarrassment, inconvenience, or unfairness to an individual.',
  source: 'Classification',
  labelType: 'Manual',
  state: 'Confirmed',
};

const DEFAULT_SEARCH = 'field=columns&value="address.street_name"';
let mockSearch = DEFAULT_SEARCH;

jest.mock('../../../hooks/useCustomLocation/useCustomLocation', () => {
  return jest.fn().mockImplementation(() => ({ search: mockSearch }));
});
jest.mock('../../../hoc/withPageLayout', () => ({
  withPageLayout: jest.fn().mockImplementation((Component) => Component),
}));
jest.mock('react-router-dom', () => ({
  ...jest.requireActual('react-router-dom'),
  useParams: jest.fn().mockReturnValue({ entityType: 'table' }),
  useNavigate: jest.fn().mockImplementation(() => mockNavigate),
}));
const mockTableData = {
  id: 'id1',
  name: 'dim_location',
  fullyQualifiedName: 'sample_data.ecommerce_db.shopify.dim_location',
  description:
    'This dimension table contains online shop information. This table contains one shop per row.',
  tableType: 'Regular',
  owners: [
    {
      id: 'id1',
      name: 'sample_data',
      type: 'User',
    },
  ],
  columns: [
    {
      name: 'shop_id',
      dataType: 'NUMERIC',
      dataTypeDisplay: 'numeric',
      description:
        'Unique identifier for the store. This column is the primary key for this table.',
      fullyQualifiedName: 'sample_data.ecommerce_db.shopify."dim.shop".shop_id',
      tags: [
        {
          tagFQN: 'PII.Sensitive',
          name: 'Sensitive',
          description:
            'PII which if lost, compromised, or disclosed without authorization, could result in substantial harm, embarrassment, inconvenience, or unfairness to an individual.',
          source: 'Classification',
          labelType: 'Manual',
          state: 'Confirmed',
        },
      ],
      constraint: 'PRIMARY_KEY',
      ordinalPosition: 1,
    },
    {
      name: 'shop.no',
      dataType: 'VARCHAR',
      dataTypeDisplay: 'varchar',
      fullyQualifiedName:
        'sample_data.ecommerce_db.shopify.dim_location."shop.no"',
      tags: [
        {
          tagFQN: 'PersonalData.Personal',
          name: 'Personal',
          source: 'Classification',
          labelType: 'Manual',
          state: 'Confirmed',
        },
      ],
      ordinalPosition: 2,
    },
  ],
};
jest.mock('../../../utils/TaskEntityFetchUtils', () => ({
  ...jest.requireActual('../../../utils/TaskEntityFetchUtils'),
  fetchEntityDetail: jest
    .fn()
    .mockImplementation((_entityType, _decodedEntityFQN, setEntityData) => {
      setEntityData(mockTableData);
    }),
  getBreadCrumbList: jest.fn().mockReturnValue([]),
}));
jest.mock('../../../utils/TaskAssigneeUtils', () => ({
  fetchOptions: jest.fn(),
}));
jest.mock('../../../utils/TaskFieldUtils', () => ({
  ...jest.requireActual('../../../utils/TaskFieldUtils'),
  getTaskMessage: jest.fn().mockReturnValue('Task message'),
  getTaskFieldColumns: jest
    .fn()
    .mockImplementation(() => mockTableData.columns),
  getColumnObjectByPath: jest.fn().mockImplementation(() => ({
    tags: mockTableData.columns[0].tags,
  })),
  getTaskEntityFQN: jest
    .fn()
    .mockReturnValue('sample_data.ecommerce_db.shopify.dim_location'),
  getTaskAssignee: jest.fn().mockReturnValue(MOCK_TASK_ASSIGNEE),
}));

const mockPayloadSchemaFields = jest
  .fn()
  .mockImplementation(({ payload, onChange }) => (
    <button
      data-testid="mock-tags-tabs"
      onClick={() =>
        onChange?.({
          ...payload,
          tagsToAdd: [mockSuggestedTag],
          tagsToRemove: [],
        })
      }>
      TagsTabs.component
    </button>
  ));

jest.mock('../shared/Assignees', () =>
  jest.fn().mockImplementation(() => <div>Assignees.component</div>)
);
jest.mock(
  '../../../components/common/TitleBreadcrumb/TitleBreadcrumb.component',
  () => jest.fn().mockImplementation(() => <div>TitleBreadcrumb.component</div>)
);
jest.mock('../../../rest/tasksAPI', () => ({
  ...jest.requireActual('../../../rest/tasksAPI'),
  createTask: jest.fn().mockResolvedValue({}),
}));
jest.mock('../../../rest/taskFormSchemasAPI', () => ({
  resolveTaskFormSchema: jest.fn().mockResolvedValue(undefined),
}));
jest.mock(
  '../../../components/ExploreV1/ExploreSearchCard/ExploreSearchCard',
  () =>
    jest.fn().mockImplementation(() => <div>ExploreSearchCard.component</div>)
);
jest.mock('../shared/TaskPayloadSchemaFields', () => ({
  __esModule: true,
  default: (props: {
    payload: Record<string, unknown>;
    onChange?: (payload: Record<string, unknown>) => void;
  }) => mockPayloadSchemaFields(props),
}));
jest.mock('../../../hooks/useFqn', () => ({
  useFqn: jest
    .fn()
    .mockReturnValue({ fqn: 'sample_data.ecommerce_db.shopify.dim_location' }),
}));

describe('UpdateTagPage', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    const { getColumnObjectByPath } = jest.requireMock(
      '../../../utils/TaskFieldUtils'
    );
    getColumnObjectByPath.mockImplementation(() => ({
      tags: mockTableData.columns[0].tags,
    }));
  });

  it('should render component', async () => {
    await act(async () => {
      render(
        <UpdateTag
          pageTitle={i18n.t('label.update-entity', {
            entity: i18n.t('label.tag'),
          })}
        />,
        { wrapper: MemoryRouter }
      );
    });

    expect(
      await screen.findByText('TitleBreadcrumb.component')
    ).toBeInTheDocument();
    expect(await screen.findByText('Assignees.component')).toBeInTheDocument();
    expect(await screen.findByText('TagsTabs.component')).toBeInTheDocument();
    expect(await screen.findByTestId('form-title')).toBeInTheDocument();
    expect(await screen.findByTestId('form-container')).toBeInTheDocument();
    expect(await screen.findByTestId('title')).toBeInTheDocument();
    expect(await screen.findByTestId('cancel-btn')).toBeInTheDocument();
    expect(await screen.findByTestId('submit-tag-request')).toBeInTheDocument();
  });

  it("should go back to previous page when 'Cancel' button is clicked", async () => {
    render(
      <UpdateTag
        pageTitle={i18n.t('label.update-entity', {
          entity: i18n.t('label.tag'),
        })}
      />,
      { wrapper: MemoryRouter }
    );
    const cancelBtn = await screen.findByTestId('cancel-btn');
    act(() => {
      fireEvent.click(cancelBtn);
    });

    expect(mockNavigate).toHaveBeenCalledWith(-1);
  });

  it('should submit form when submit button is clicked', async () => {
    const mockCreateTask = createTask as jest.Mock;
    render(
      <UpdateTag
        pageTitle={i18n.t('label.update-entity', {
          entity: i18n.t('label.tag'),
        })}
      />,
      { wrapper: MemoryRouter }
    );

    const submitBtn = await screen.findByTestId('submit-tag-request');

    await act(async () => {
      fireEvent.click(submitBtn);
    });

    const expectedTags = [
      {
        tagFQN: 'PII.Sensitive',
        name: 'Sensitive',
        description:
          'PII which if lost, compromised, or disclosed without authorization, could result in substantial harm, embarrassment, inconvenience, or unfairness to an individual.',
        source: 'Classification',
        labelType: 'Manual',
        state: 'Confirmed',
      },
    ];

    expect(mockCreateTask).toHaveBeenCalledWith({
      name: 'Task message',
      category: 'MetadataUpdate',
      type: 'TagUpdate',
      priority: 'Medium',
      about: '<#E::table::sample_data.ecommerce_db.shopify.dim_location>',
      assignees: ['sample_data'],
      payload: {
        fieldPath: 'columns.address.street_name.tags',
        currentTags: expectedTags,
        tagsToAdd: [],
        tagsToRemove: [],
        operation: 'Replace',
      },
    });
  });

  it('should allow adding suggested tags when the current field has no tags', async () => {
    const mockCreateTask = createTask as jest.Mock;
    const { getColumnObjectByPath } = jest.requireMock(
      '../../../utils/TaskFieldUtils'
    );
    getColumnObjectByPath.mockImplementation(() => ({ tags: [] }));

    render(
      <UpdateTag
        pageTitle={i18n.t('label.update-entity', {
          entity: i18n.t('label.tag'),
        })}
      />,
      { wrapper: MemoryRouter }
    );

    fireEvent.click(await screen.findByTestId('mock-tags-tabs'));

    await act(async () => {
      fireEvent.click(await screen.findByTestId('submit-tag-request'));
    });

    expect(mockCreateTask).toHaveBeenCalledWith({
      name: 'Task message',
      category: 'MetadataUpdate',
      type: 'TagUpdate',
      priority: 'Medium',
      about: '<#E::table::sample_data.ecommerce_db.shopify.dim_location>',
      assignees: ['sample_data'],
      payload: {
        fieldPath: 'columns.address.street_name.tags',
        currentTags: [],
        tagsToAdd: [mockSuggestedTag],
        tagsToRemove: [],
        operation: 'Replace',
      },
    });
  });

  it('should take the current tags from a column whose name has a dot', async () => {
    const mockCreateTask = createTask as jest.Mock;
    const { getColumnObjectByPath } = jest.requireMock(
      '../../../utils/TaskFieldUtils'
    );
    const stubImplementation = getColumnObjectByPath.getMockImplementation();
    getColumnObjectByPath.mockImplementation(
      jest.requireActual('../../../utils/TaskFieldUtils').getColumnObjectByPath
    );
    mockSearch = 'field=columns&value=""shop.no""';

    try {
      render(
        <UpdateTag
          pageTitle={i18n.t('label.update-entity', {
            entity: i18n.t('label.tag'),
          })}
        />,
        { wrapper: MemoryRouter }
      );

      await act(async () => {
        fireEvent.click(await screen.findByTestId('submit-tag-request'));
      });

      expect(mockCreateTask).toHaveBeenCalledWith(
        expect.objectContaining({
          payload: expect.objectContaining({
            fieldPath: 'columns."shop.no".tags',
            currentTags: mockTableData.columns[1].tags,
          }),
        })
      );
    } finally {
      mockSearch = DEFAULT_SEARCH;
      getColumnObjectByPath.mockImplementation(stubImplementation);
    }
  });
});
