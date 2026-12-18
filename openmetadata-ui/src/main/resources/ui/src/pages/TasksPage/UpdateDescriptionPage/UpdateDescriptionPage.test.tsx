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
import { MOCK_TASK_ASSIGNEE } from '../../../mocks/Task.mock';
import { createTask } from '../../../rest/tasksAPI';
import i18n from '../../../utils/i18next/LocalUtil';
import UpdateDescription from './UpdateDescriptionPage';
const mockNavigate = jest.fn();
const DEFAULT_SEARCH = '?field=columns&value=shop_id';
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
      tags: [],
      constraint: 'PRIMARY_KEY',
      ordinalPosition: 1,
    },
    {
      name: 'shop.no',
      dataType: 'VARCHAR',
      dataTypeDisplay: 'varchar',
      description: 'Shop number, a column whose name has a dot.',
      fullyQualifiedName:
        'sample_data.ecommerce_db.shopify.dim_location."shop.no"',
      tags: [],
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
    description: mockTableData.columns[0].description,
  })),
  getTaskAssignee: jest.fn().mockReturnValue(MOCK_TASK_ASSIGNEE),
  getTaskEntityFQN: jest
    .fn()
    .mockReturnValue('sample_data.ecommerce_db.shopify.dim_location'),
}));
jest.mock('../shared/Assignees', () =>
  jest.fn().mockImplementation(() => <div>Assignees.component</div>)
);
jest.mock(
  '../../../components/ExploreV1/ExploreSearchCard/ExploreSearchCard',
  () =>
    jest.fn().mockImplementation(() => <div>ExploreSearchCard.component</div>)
);
jest.mock(
  '../../../components/common/TitleBreadcrumb/TitleBreadcrumb.component',
  () => jest.fn().mockImplementation(() => <div>TitleBreadcrumb.component</div>)
);
jest.mock('../shared/TaskPayloadSchemaFields', () =>
  jest
    .fn()
    .mockImplementation(() => (
      <div data-testid="description-tabs">RichTextEditor.component</div>
    ))
);
jest.mock('../../../rest/taskFormSchemasAPI', () => ({
  resolveTaskFormSchema: jest.fn().mockResolvedValue(undefined),
}));
jest.mock('../../../rest/tasksAPI', () => ({
  ...jest.requireActual('../../../rest/tasksAPI'),
  createTask: jest.fn().mockResolvedValue({}),
}));
jest.mock('../../../hooks/useFqn', () => ({
  useFqn: jest
    .fn()
    .mockReturnValue({ fqn: 'sample_data.ecommerce_db.shopify.dim_location' }),
}));

describe('UpdateDescriptionPage', () => {
  it('should render component', async () => {
    render(
      <UpdateDescription pageTitle={i18n.t('label.update-description')} />
    );

    expect(
      await screen.findByText('TitleBreadcrumb.component')
    ).toBeInTheDocument();
    expect(await screen.findByText('Assignees.component')).toBeInTheDocument();
    expect(
      await screen.findByText('RichTextEditor.component')
    ).toBeInTheDocument();
    expect(await screen.findByTestId('form-title')).toBeInTheDocument();
    expect(await screen.findByTestId('form-container')).toBeInTheDocument();
    expect(await screen.findByTestId('title')).toBeInTheDocument();
    expect(await screen.findByTestId('cancel-btn')).toBeInTheDocument();
    expect(await screen.findByTestId('submit-btn')).toBeInTheDocument();
  });

  it("should go back to previous page when 'Cancel' button is clicked", async () => {
    render(
      <UpdateDescription pageTitle={i18n.t('label.update-description')} />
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
      <UpdateDescription pageTitle={i18n.t('label.update-description')} />
    );
    const submitBtn = await screen.findByTestId('submit-btn');

    await act(async () => {
      fireEvent.click(submitBtn);
    });

    expect(mockCreateTask).toHaveBeenCalledWith({
      name: 'Task message',
      category: 'MetadataUpdate',
      type: 'DescriptionUpdate',
      priority: 'Medium',
      about: '<#E::table::sample_data.ecommerce_db.shopify.dim_location>',
      assignees: ['sample_data'],
      payload: {
        newDescription:
          'Unique identifier for the store. This column is the primary key for this table.',
        currentDescription:
          'Unique identifier for the store. This column is the primary key for this table.',
        fieldPath: 'columns.shop_id.description',
      },
    });
  });

  it('should render description editor when current description is empty', async () => {
    const { getColumnObjectByPath } = jest.requireMock(
      '../../../utils/TaskFieldUtils'
    );
    getColumnObjectByPath.mockReturnValueOnce({
      description: '',
    });

    render(
      <UpdateDescription pageTitle={i18n.t('label.update-description')} />
    );

    expect(await screen.findByTestId('description-tabs')).toBeInTheDocument();
    expect(
      await screen.findByText('RichTextEditor.component')
    ).toBeInTheDocument();
  });

  describe('for a column whose name has a dot', () => {
    const { getColumnObjectByPath } = jest.requireMock(
      '../../../utils/TaskFieldUtils'
    );
    const defaultImplementation = getColumnObjectByPath.getMockImplementation();

    beforeEach(() => {
      mockSearch = '?field=columns&value=""shop.no""';
      getColumnObjectByPath.mockImplementation(
        jest.requireActual('../../../utils/TaskFieldUtils')
          .getColumnObjectByPath
      );
    });

    afterEach(() => {
      mockSearch = DEFAULT_SEARCH;
      getColumnObjectByPath.mockImplementation(defaultImplementation);
    });

    it('should take the current description from that column, not the table', async () => {
      const mockCreateTask = createTask as jest.Mock;
      render(
        <UpdateDescription pageTitle={i18n.t('label.update-description')} />
      );
      const submitBtn = await screen.findByTestId('submit-btn');

      await act(async () => {
        fireEvent.click(submitBtn);
      });

      expect(mockCreateTask).toHaveBeenLastCalledWith(
        expect.objectContaining({
          payload: {
            newDescription: 'Shop number, a column whose name has a dot.',
            currentDescription: 'Shop number, a column whose name has a dot.',
            fieldPath: 'columns."shop.no".description',
          },
        })
      );
    });
  });
});
