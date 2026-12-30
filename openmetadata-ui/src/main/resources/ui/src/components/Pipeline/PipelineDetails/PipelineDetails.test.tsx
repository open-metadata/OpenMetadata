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

import {
  findByTestId,
  findByText,
  render,
  screen,
} from '@testing-library/react';
import { MemoryRouter, useParams } from 'react-router-dom';
import { OperationPermission } from '../../../context/PermissionProvider/PermissionProvider.interface';
import { EntityTabs } from '../../../enums/entity.enum';
import { ResourceEntity } from '../../../enums/permissions.enum';
import { Pipeline } from '../../../generated/entity/data/pipeline';
import { Paging } from '../../../generated/type/paging';
import { mockPipelineDetails } from '../../../utils/mocks/PipelineDetailsUtils.mock';
import { getDerivedPermissionFlags } from '../../../utils/PermissionDerivation';
import { DEFAULT_ENTITY_PERMISSION } from '../../../utils/PermissionsUtils';
// Mocked below via jest.mock('../../../utils/ToastUtils', ...) — imported here only to
// assert on it.
import { showErrorToast } from '../../../utils/ToastUtils';
import PageLayoutV1 from '../../PageLayoutV1/PageLayoutV1';
import PipelineDetails from './PipelineDetails.component';
import { PipeLineDetailsProp } from './PipelineDetails.interface';

// The component now reads permissions via useEntityPermissions rather than the raw
// PermissionProvider context — see TableDetailsPageV1.test.tsx's setMockPermissions for
// the full rationale (partial-object fidelity, mockReturnValue over mockImplementationOnce,
// the `deleted`-gating blind spot), mirrored here without repeating it.
const mockUseEntityPermissions = jest.fn();

const setMockPermissions = (
  overrides: Partial<OperationPermission> = {},
  {
    isLoading = false,
    error = null as unknown,
  }: { isLoading?: boolean; error?: unknown } = {}
) => {
  const permissions = overrides as OperationPermission;
  mockUseEntityPermissions.mockReturnValue({
    permissions,
    isLoading,
    error,
    refresh: jest.fn(),
    ...getDerivedPermissionFlags(permissions, false),
  });
};

jest.mock('../../../hooks/useEntityPermissions/useEntityPermissions', () => ({
  useEntityPermissions: (...args: unknown[]) =>
    mockUseEntityPermissions(...args),
}));

const mockTasks = [
  {
    name: 'snowflake_task',
    displayName: 'Snowflake Task',
    description: 'Airflow operator to perform ETL on snowflake tables',
    sourceUrl:
      'http://localhost:8080/taskinstance/list/?_flt_3_dag_id=assert_table_exists',
    downstreamTasks: ['assert_table_exists'],
    taskType: 'SnowflakeOperator',
  },
  {
    name: 'assert_table_exists',
    displayName: 'Assert Table Exists',
    description: 'Assert if a table exists',
    sourceUrl:
      'http://localhost:8080/taskinstance/list/?_flt_3_dag_id=assert_table_exists',
    downstreamTasks: [],
    taskType: 'HiveOperator',
  },
];

const mockTaskUpdateHandler = jest.fn();

const PipelineDetailsProps: PipeLineDetailsProp = {
  pipelineDetails: { id: 'pipeline-id', tasks: mockTasks } as Pipeline,
  taskUpdateHandler: mockTaskUpdateHandler,
  fetchPipeline: jest.fn(),
  followPipelineHandler: jest.fn(),
  unFollowPipelineHandler: jest.fn(),
  settingsUpdateHandler: jest.fn(),
  descriptionUpdateHandler: jest.fn(),
  versionHandler: jest.fn(),
  pipelineFQN: '',
  paging: {} as Paging,
  onExtensionUpdate: jest.fn(),
  handleToggleDelete: jest.fn(),
  onUpdateVote: jest.fn(),
  onPipelineUpdate: jest.fn(),
};

jest.mock(
  `../../ActivityFeed/ActivityFeedTab/ActivityFeedTab.component`,
  () => ({
    ActivityFeedTab: jest.fn().mockReturnValue(<p>testActivityFeedTab</p>),
  })
);

jest.mock('@openmetadata/ui-core-components', () => ({
  ...jest.requireActual('@openmetadata/ui-core-components'),
  Owner: jest.fn().mockReturnValue(null),
}));

jest.mock('../../Entity/EntityRightPanel/EntityRightPanel', () => {
  return jest.fn().mockReturnValue(<p>EntityRightPanel</p>);
});

jest.mock('../../../hooks/useApplicationStore', () => ({
  useApplicationStore: jest.fn().mockReturnValue({
    currentUser: {
      id: 'testUser',
    },
    selectedPersona: {
      id: 'personaid',
      name: 'persona name',
      description: 'persona description',
      type: 'persona type',
      owner: 'persona owner',
    },
  }),
}));

jest.mock('../Execution/Execution.component', () => {
  return jest.fn().mockImplementation(() => <p>Executions</p>);
});

jest.mock('../../Database/ColumnFilter/ColumnFilter.component', () => {
  return jest.fn().mockImplementation(() => <p>ColumnFilter</p>);
});

jest.mock('../../Database/TableDescription/TableDescription.component', () => {
  return jest.fn().mockImplementation(() => <p>TableDescription</p>);
});

jest.mock(
  '../../DataAssets/DataAssetsHeader/DataAssetsHeader.component',
  () => ({
    DataAssetsHeader: jest.fn().mockReturnValue(<p>testDataAssetsHeader</p>),
  })
);

jest.mock(
  '../../Modals/ModalWithMarkdownEditor/ModalWithMarkdownEditor',
  () => ({
    ModalWithMarkdownEditor: jest
      .fn()
      .mockReturnValue(<p>testModalWithMarkdownEditor</p>),
  })
);

jest.mock('../../common/TabsLabel/TabsLabel.component', () => {
  return jest.fn().mockImplementation(({ name }) => <p>{name}</p>);
});

jest.mock('../../common/EntityDescription/Description', () => {
  return jest.fn().mockReturnValue(<p>Description</p>);
});

jest.mock('react-router-dom', () => ({
  ...jest.requireActual('react-router-dom'),
  useParams: jest.fn().mockImplementation(() => ({ tab: 'tasks' })),
}));

jest.mock('../../Lineage/Lineage.component', () => {
  return jest
    .fn()
    .mockReturnValue(<p data-testid="lineage-details">Lineage</p>);
});

jest.mock('../TasksDAGView/TasksDAGView', () => {
  return jest.fn().mockReturnValue(<p data-testid="tasks-dag">Tasks DAG</p>);
});

jest.mock('../../PageLayoutV1/PageLayoutV1', () => {
  return jest.fn().mockImplementation(({ children }) => <div>{children}</div>);
});

jest.mock('../../../utils/TableTags/TableTags.utils', () => ({
  getAllTags: jest.fn().mockReturnValue([]),
  getFilteredTagsData: jest.fn((data) => data),
  getFilterTags: jest.fn().mockReturnValue([]),
}));

jest.mock('../../common/CustomPropertyTable/CustomPropertyTable', () => ({
  CustomPropertyTable: jest
    .fn()
    .mockReturnValue(<p>CustomPropertyTable.component</p>),
}));

jest.mock('../../../hooks/useEntityFeedCounts', () => ({
  useEntityFeedCounts: jest.fn().mockReturnValue({
    feedCount: jest.requireActual('../../../constants/entity.constants')
      .FEED_COUNT_INITIAL_DATA,
    getEntityFeedCount: jest.fn(),
    handleFeedCount: jest.fn(),
  }),
}));

jest.mock('../../../utils/TagsUtils', () => ({
  createTagObject: jest.fn().mockReturnValue([]),
  updateTierTag: jest.fn().mockReturnValue([]),
  getTagPlaceholder: jest.fn().mockReturnValue(''),
}));

jest.mock('../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
  showSuccessToast: jest.fn(),
}));

jest.mock('../../ActivityFeed/ActivityThreadPanel/ActivityThreadPanel', () => ({
  ActivityThreadPanel: jest.fn().mockReturnValue(<p>ActivityThreadPanel</p>),
}));

jest.mock('../../AppRouter/withActivityFeed', () => ({
  withActivityFeed: jest.fn().mockImplementation((component) => component),
}));

jest.mock(
  '../../ActivityFeed/ActivityFeedProvider/ActivityFeedProvider',
  () => ({
    useActivityFeedProvider: jest.fn().mockReturnValue({
      feedCount: 0,
      entityFieldThreadCount: [],
      entityFieldTaskCount: [],
      createThread: jest.fn(),
      postFeedHandler: jest.fn(),
      deletePostHandler: jest.fn(),
      updateThreadHandler: jest.fn(),
      fetchFeedHandler: jest.fn(),
    }),
  })
);

jest.mock('../../../utils/TablePureUtils', () => ({
  getTagsWithoutTier: jest.fn().mockReturnValue([]),
  getTierTags: jest.fn().mockReturnValue([]),
}));

jest.mock('../../../utils/TableUtils', () => ({
  getTableExpandableConfig: jest.fn().mockReturnValue({}),
}));

jest.mock('../Execution/Execution.component', () => {
  return jest.fn().mockImplementation(() => <p>Executions</p>);
});
jest.mock('../../Database/TableTags/TableTags.component', () =>
  jest
    .fn()
    .mockImplementation(() => (
      <div data-testid="table-tag-container">Table Tag Container</div>
    ))
);

jest.mock('../../../hoc/LimitWrapper', () => {
  return jest.fn().mockImplementation(({ children }) => <div>{children}</div>);
});

jest.mock('../../Customization/GenericProvider/GenericProvider', () => ({
  GenericProvider: jest
    .fn()
    .mockImplementation(({ children }) => <div>{children}</div>),
}));

jest.mock('../../Customization/GenericProvider/GenericContext', () => ({
  useGenericContext: jest.fn().mockReturnValue({
    data: mockPipelineDetails,
    permissions: DEFAULT_ENTITY_PERMISSION,
  }),
}));

jest.mock('../../../constants/constants', () => ({
  getEntityDetailsPath: jest.fn(),
}));

jest.mock('../../../utils/EntityPureUtils', () => ({
  getEntityFeedLink: jest.fn(),
}));

jest.mock('../../../utils/EntityNameUtils', () => ({
  getEntityName: jest.fn().mockReturnValue('testEntityName'),
}));

jest.mock('../../../utils/EntitySortUtils', () => ({
  getColumnSorter: jest.fn().mockImplementation(() => {
    return () => 1;
  }),
}));

jest.mock('../../../rest/pipelineAPI', () => ({
  restorePipeline: jest.fn().mockImplementation(() => Promise.resolve()),
}));

jest.mock('../../../hooks/useCustomPages', () => ({
  useCustomPages: jest.fn().mockReturnValue([]),
}));

jest.mock('../../../constants/LeftSidebar.constants', () => ({
  SIDEBAR_NESTED_KEYS: {},
  SIDEBAR_LIST: [],
}));

describe('Test PipelineDetails component', () => {
  beforeEach(() => {
    setMockPermissions(DEFAULT_ENTITY_PERMISSION);
  });

  // Guardrail: the component calls useEntityPermissions with an `{ id }` identifier — a
  // regression that swapped in the raw fqn/undefined would silently fetch under a
  // different cache key. See TableDetailsPageV1.test.tsx's afterEach for the general
  // rationale on asserting the (resource, identifier) pair.
  afterEach(() => {
    const calls = mockUseEntityPermissions.mock.calls;
    if (calls.length === 0) {
      return;
    }
    const [expectedResource, expectedIdentifier] = calls[0];
    calls.forEach(([resource, identifier]) => {
      expect(resource).toBe(expectedResource);
      expect(identifier).toBe(expectedIdentifier);
    });
  });

  it('should fetch permissions by id, not fqn', () => {
    render(<PipelineDetails {...PipelineDetailsProps} />, {
      wrapper: MemoryRouter,
    });

    expect(mockUseEntityPermissions).toHaveBeenCalledWith(
      ResourceEntity.PIPELINE,
      { id: 'pipeline-id' },
      { deleted: false }
    );
  });

  it('shows the permission-fetch error toast when the hook reports an error', () => {
    setMockPermissions(DEFAULT_ENTITY_PERMISSION, {
      error: new Error('permission fetch failed'),
    });

    render(<PipelineDetails {...PipelineDetailsProps} />, {
      wrapper: MemoryRouter,
    });

    // t() is globally mocked to the identity function (see src/setupTests.js), so the
    // interpolated `entity` option collapses out and only the outer key survives.
    expect(showErrorToast).toHaveBeenCalledWith(
      'server.fetch-entity-permissions-error'
    );
  });

  it('Checks if the PipelineDetails component has all the proper components rendered', async () => {
    const { container } = render(
      <PipelineDetails {...PipelineDetailsProps} />,
      {
        wrapper: MemoryRouter,
      }
    );

    const tasksTab = await findByText(container, 'label.task-plural');
    const activityFeedTab = await findByText(
      container,
      'label.activity-feed-and-task-plural'
    );
    const lineageTab = await findByText(container, 'label.lineage');
    const executionsTab = await findByText(container, 'label.execution-plural');
    const customPropertiesTab = await findByText(
      container,
      'label.custom-property-plural'
    );

    expect(tasksTab).toBeInTheDocument();
    expect(activityFeedTab).toBeInTheDocument();
    expect(lineageTab).toBeInTheDocument();
    expect(executionsTab).toBeInTheDocument();
    expect(customPropertiesTab).toBeInTheDocument();
  });

  it('Check if active tab is tasks', async () => {
    render(<PipelineDetails {...PipelineDetailsProps} />, {
      wrapper: MemoryRouter,
    });
    const taskDetail = await screen.findByText('label.task-plural');

    expect(taskDetail).toBeInTheDocument();
  });

  it('Check if active tab is activity feed', async () => {
    (useParams as jest.Mock).mockReturnValue({ tab: EntityTabs.ACTIVITY_FEED });

    const { container } = render(
      <PipelineDetails {...PipelineDetailsProps} />,
      {
        wrapper: MemoryRouter,
      }
    );

    const activityFeedList = await findByText(container, 'testActivityFeedTab');

    expect(activityFeedList).toBeInTheDocument();
  });

  it('should render execution tab', async () => {
    (useParams as jest.Mock).mockReturnValue({ tab: EntityTabs.EXECUTIONS });
    const { container } = render(
      <PipelineDetails {...PipelineDetailsProps} />,
      {
        wrapper: MemoryRouter,
      }
    );

    const executions = await findByText(container, 'Executions');

    expect(executions).toBeInTheDocument();
  });

  it('Check if active tab is lineage', async () => {
    (useParams as jest.Mock).mockReturnValue({ tab: EntityTabs.LINEAGE });
    const { container } = render(
      <PipelineDetails {...PipelineDetailsProps} />,
      {
        wrapper: MemoryRouter,
      }
    );
    const lineage = await findByTestId(container, 'lineage-details');

    expect(lineage).toBeInTheDocument();
  });

  it('Check if active tab is custom properties', async () => {
    (useParams as jest.Mock).mockReturnValue({
      tab: EntityTabs.CUSTOM_PROPERTIES,
    });
    const { container } = render(
      <PipelineDetails {...PipelineDetailsProps} />,
      {
        wrapper: MemoryRouter,
      }
    );

    const customProperties = await findByText(
      container,
      'CustomPropertyTable.component'
    );

    expect(customProperties).toBeInTheDocument();
  });

  it('should pass entity name as pageTitle to PageLayoutV1', () => {
    render(<PipelineDetails {...PipelineDetailsProps} />, {
      wrapper: MemoryRouter,
    });

    expect(PageLayoutV1).toHaveBeenCalledWith(
      expect.objectContaining({
        pageTitle: 'testEntityName',
      }),
      expect.anything()
    );
  });
});
