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

import { ContextCard } from '@openmetadata/ui-core-components';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import {
  act,
  fireEvent,
  render as renderWithClient,
  screen,
  waitFor,
} from '@testing-library/react';
import { ReactElement, ReactNode } from 'react';
import { EntityType } from '../../../enums/entity.enum';
import { ServiceCategoryPlural } from '../../../enums/service.enum';
import { MOCK_TAG_DATA, MOCK_TAG_ENCODED_FQN } from '../../../mocks/Tags.mock';
import { getAlertsFromName } from '../../../rest/alertsAPI';
import { getApiCollectionByFQN } from '../../../rest/apiCollectionsAPI';
import { getApiEndPointByFQN } from '../../../rest/apiEndpointsAPI';
import { getApplicationByName } from '../../../rest/applicationAPI';
import { getMarketPlaceApplicationByFqn } from '../../../rest/applicationMarketPlaceAPI';
import { getBotByName } from '../../../rest/botsAPI';
import { getChartByFqn } from '../../../rest/chartsAPI';
import { getContract } from '../../../rest/contractAPI';
import { getDataProductByName } from '../../../rest/dataProductAPI';
import { getDomainByName } from '../../../rest/domainAPI';
import {
  getGlossariesByName,
  getGlossaryTermByFQN,
} from '../../../rest/glossaryAPI';
import { getListTestCaseIncidentStatusFromSearch } from '../../../rest/incidentManagerAPI';
import { getIngestionPipelineByFqn } from '../../../rest/ingestionPipelineAPI';
import { getKPIByName } from '../../../rest/KpiAPI';
import { getTypeByFQN } from '../../../rest/metadataTypeAPI';
import { getMetricByFqn } from '../../../rest/metricsAPI';
import { getPersonaByName } from '../../../rest/PersonaAPI';
import { getQueryByFqn } from '../../../rest/queryAPI';
import { getPolicyByName, getRoleByName } from '../../../rest/rolesAPIV1';
import { getSearchIndexDetailsByFQN } from '../../../rest/SearchIndexAPI';
import { getServiceByFQN } from '../../../rest/serviceAPI';
import {
  getLatestTableProfileByFqn,
  getTableDetailsByFQN,
} from '../../../rest/tableAPI';
import { getClassificationByName, getTagByFqn } from '../../../rest/tagAPI';
import { getTeamByName } from '../../../rest/teamsAPI';
import {
  getTestCaseByFqn,
  getTestCaseExecutionSummary,
  getTestSuiteByName,
} from '../../../rest/testAPI';
import { getUserByName } from '../../../rest/userAPI';
import EntityPopOverCard, { PopoverContent } from './EntityPopOverCard';

jest.mock('../../../utils/FqnUtils', () => ({
  getTableFQNFromColumnFQN: jest.fn(),
  getPartialNameFromFQN: jest.fn().mockReturnValue(''),
}));

jest.mock('../../../utils/EntityNameUtils', () => ({
  getEntityName: jest.fn(),
  EntityTypeName: { table: 'label.table' },
}));

jest.mock('../../../utils/StringUtils', () => ({
  getDecodedFqn: jest.fn(),
  getEncodedFqn: jest.fn(),
}));

jest.mock('../../common/Loader/Loader', () => {
  return jest.fn().mockImplementation(() => <p>Loader</p>);
});

jest.mock('../../../rest/dashboardAPI', () => ({
  getDashboardByFqn: jest.fn().mockImplementation(() => Promise.resolve({})),
}));

jest.mock('../../../rest/dataModelsAPI', () => ({
  getDataModelDetailsByFQN: jest
    .fn()
    .mockImplementation(() => Promise.resolve({})),
}));

jest.mock('../../../rest/dataProductAPI', () => ({
  getDataProductByName: jest.fn().mockImplementation(() => Promise.resolve({})),
}));

jest.mock('../../../rest/databaseAPI', () => ({
  getDatabaseDetailsByFQN: jest
    .fn()
    .mockImplementation(() => Promise.resolve({})),
  getDatabaseSchemaDetailsByFQN: jest
    .fn()
    .mockImplementation(() => Promise.resolve({})),
}));

jest.mock('../../../rest/domainAPI', () => ({
  getDomainByName: jest.fn().mockImplementation(() => Promise.resolve({})),
}));

jest.mock('../../../rest/glossaryAPI', () => ({
  getGlossariesByName: jest.fn().mockImplementation(() => Promise.resolve({})),
  getGlossaryTermByFQN: jest.fn().mockImplementation(() => Promise.resolve({})),
}));

jest.mock('../../../rest/mlModelAPI', () => ({
  getMlModelByFQN: jest.fn().mockImplementation(() => Promise.resolve({})),
}));

jest.mock('../../../rest/pipelineAPI', () => ({
  getPipelineByFqn: jest.fn().mockImplementation(() => Promise.resolve({})),
}));

jest.mock('../../../rest/storageAPI', () => ({
  getContainerByFQN: jest.fn().mockImplementation(() => Promise.resolve({})),
}));

jest.mock('../../../rest/storedProceduresAPI', () => ({
  getStoredProceduresDetailsByFQN: jest
    .fn()
    .mockImplementation(() => Promise.resolve({})),
}));

jest.mock('../../../rest/tableAPI', () => ({
  getTableDetailsByFQN: jest.fn().mockImplementation(() => Promise.resolve({})),
  getLatestTableProfileByFqn: jest
    .fn()
    .mockImplementation(() => Promise.resolve({})),
  getColumnByFQN: jest.fn().mockImplementation(() => Promise.resolve({})),
}));

jest.mock('../../../rest/tagAPI', () => ({
  getTagByFqn: jest.fn().mockImplementation(() => Promise.resolve({})),
  getClassificationByName: jest
    .fn()
    .mockImplementation(() => Promise.resolve({})),
}));

// The domain and data product cards count their assets through search.
jest.mock('../../../rest/searchAPI', () => ({
  searchQuery: jest
    .fn()
    .mockImplementation(() =>
      Promise.resolve({ hits: { total: { value: 0 } } })
    ),
}));

jest.mock('../../../rest/topicsAPI', () => ({
  getTopicByFqn: jest.fn().mockImplementation(() => Promise.resolve({})),
}));

jest.mock('../../../rest/alertsAPI', () => ({
  getAlertsFromName: jest.fn().mockImplementation(() => Promise.resolve({})),
}));

jest.mock('../../../rest/apiCollectionsAPI', () => ({
  getApiCollectionByFQN: jest
    .fn()
    .mockImplementation(() => Promise.resolve({})),
}));

jest.mock('../../../rest/apiEndpointsAPI', () => ({
  getApiEndPointByFQN: jest.fn().mockImplementation(() => Promise.resolve({})),
}));

jest.mock('../../../rest/applicationAPI', () => ({
  getApplicationByName: jest.fn().mockImplementation(() => Promise.resolve({})),
}));

jest.mock('../../../rest/applicationMarketPlaceAPI', () => ({
  getMarketPlaceApplicationByFqn: jest
    .fn()
    .mockImplementation(() => Promise.resolve({})),
}));

jest.mock('../../../rest/chartsAPI', () => ({
  getChartByFqn: jest.fn().mockImplementation(() => Promise.resolve({})),
}));

jest.mock('../../../rest/contractAPI', () => ({
  getContract: jest.fn().mockImplementation(() => Promise.resolve({})),
}));

jest.mock('../../../rest/KpiAPI', () => ({
  getKPIByName: jest.fn().mockImplementation(() => Promise.resolve({})),
}));

jest.mock('../../../rest/metadataTypeAPI', () => ({
  getTypeByFQN: jest.fn().mockImplementation(() => Promise.resolve({})),
}));

jest.mock('../../../rest/metricsAPI', () => ({
  getMetricByFqn: jest.fn().mockImplementation(() => Promise.resolve({})),
}));

jest.mock('../../../rest/PersonaAPI', () => ({
  getPersonaByName: jest.fn().mockImplementation(() => Promise.resolve({})),
}));

jest.mock('../../../rest/rolesAPIV1', () => ({
  getPolicyByName: jest.fn().mockImplementation(() => Promise.resolve({})),
  getRoleByName: jest.fn().mockImplementation(() => Promise.resolve({})),
}));

jest.mock('../../../rest/SearchIndexAPI', () => ({
  getSearchIndexDetailsByFQN: jest
    .fn()
    .mockImplementation(() => Promise.resolve({})),
}));

jest.mock('../../../rest/serviceAPI', () => ({
  getServiceByFQN: jest.fn().mockImplementation(() => Promise.resolve({})),
}));

jest.mock('../../../rest/incidentManagerAPI', () => ({
  getListTestCaseIncidentStatusFromSearch: jest
    .fn()
    .mockImplementation(() => Promise.resolve({ data: [] })),
}));

jest.mock('../../../rest/testAPI', () => ({
  getTestCaseByFqn: jest.fn().mockImplementation(() => Promise.resolve({})),
  getTestSuiteByName: jest.fn().mockImplementation(() => Promise.resolve({})),
  getTestCaseExecutionSummary: jest
    .fn()
    .mockImplementation(() => Promise.resolve({})),
}));

jest.mock('../../../rest/teamsAPI', () => ({
  getTeamByName: jest.fn().mockImplementation(() => Promise.resolve({})),
}));

jest.mock('../../../rest/botsAPI', () => ({
  getBotByName: jest.fn().mockImplementation(() => Promise.resolve({})),
}));

jest.mock('../../../rest/userAPI', () => ({
  getUserByName: jest.fn().mockImplementation(() => Promise.resolve({})),
}));

jest.mock('../../../rest/queryAPI', () => ({
  getQueryByFqn: jest.fn().mockImplementation(() => Promise.resolve({})),
}));

jest.mock('../../../rest/ingestionPipelineAPI', () => ({
  getIngestionPipelineByFqn: jest
    .fn()
    .mockImplementation(() => Promise.resolve({})),
}));

// One client per test: the card's queries keep their own gcTime, so a shared
// client would carry one test's entity into the next.
let queryClient: QueryClient;

const render = (ui: ReactElement) =>
  renderWithClient(ui, {
    wrapper: ({ children }: { children: ReactNode }) => (
      <QueryClientProvider client={queryClient}>{children}</QueryClientProvider>
    ),
  });

describe('Test EntityPopoverCard component', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    queryClient = new QueryClient({
      defaultOptions: { queries: { retry: false } },
    });
  });

  afterEach(() => {
    queryClient.clear();
  });

  it('EntityPopoverCard should render element', () => {
    render(
      <EntityPopOverCard
        entityFQN={MOCK_TAG_ENCODED_FQN}
        entityType={EntityType.TAG}>
        <div data-testid="popover-container">Test_Popover</div>
      </EntityPopOverCard>
    );

    expect(screen.getByTestId('popover-container')).toBeInTheDocument();
  });

  it('opens at once with the name and path from the FQN while the entity loads', async () => {
    (getTableDetailsByFQN as jest.Mock).mockImplementationOnce(
      () => new Promise(() => undefined)
    );

    render(
      <PopoverContent
        entityFQN="sample_data.ecommerce_db.shopify.dim_address"
        entityType={EntityType.TABLE}
      />
    );

    expect(screen.getByTestId('context-card-title')).toHaveTextContent(
      'dim_address'
    );
    expect(screen.getByTestId('context-card-path')).toHaveTextContent(
      'sample_data'
    );

    // The request is in flight and never answers: the card stays in its loading shape.
    await waitFor(() => expect(getTableDetailsByFQN).toHaveBeenCalled());

    expect(
      screen.getAllByTestId('context-card-pill-skeleton').length
    ).toBeGreaterThan(0);
  });

  it('renders the minimal card for a type with no hover-card config', async () => {
    (getTagByFqn as jest.Mock).mockImplementationOnce(() =>
      Promise.resolve(MOCK_TAG_DATA)
    );

    await act(async () => {
      render(
        <PopoverContent
          entityFQN={MOCK_TAG_ENCODED_FQN}
          entityType={EntityType.TAG}
        />
      );
    });

    expect(
      await screen.findByText(MOCK_TAG_DATA.name, {
        selector: '[data-testid="context-card-title"]',
      })
    ).toBeInTheDocument();
    expect(screen.getByTestId('context-card-description')).toHaveTextContent(
      MOCK_TAG_DATA.description
    );
  });

  it('keeps the header, never a blank card, when the request fails', async () => {
    (getTagByFqn as jest.Mock).mockImplementationOnce(() =>
      Promise.reject({ response: { data: { message: 'Error!' } } })
    );

    await act(async () => {
      render(
        <PopoverContent entityFQN="Mock.Tag_1" entityType={EntityType.TAG} />
      );
    });

    await waitFor(() =>
      expect(screen.queryByTestId('context-card-pill-skeleton')).toBeNull()
    );

    expect(screen.getByTestId('context-card-title')).toHaveTextContent('Tag_1');
    expect(screen.queryByTestId('context-card-no-access')).toBeNull();
  });

  it('says the details could not be loaded when the entity is not found', async () => {
    (getTagByFqn as jest.Mock).mockImplementationOnce(() =>
      Promise.reject({ response: { status: 404 } })
    );

    await act(async () => {
      render(
        <PopoverContent entityFQN="Mock.Tag_1" entityType={EntityType.TAG} />
      );
    });

    expect(
      await screen.findByText('message.hover-card-entity-unavailable')
    ).toBeInTheDocument();
    expect(screen.getByTestId('context-card-title')).toHaveTextContent('Tag_1');
    expect(screen.queryByTestId('context-card-no-access')).toBeNull();
  });

  it('shows the no-access card when the api returns 403', async () => {
    (getTagByFqn as jest.Mock).mockImplementationOnce(() =>
      Promise.reject({
        response: { status: 403, data: { message: 'Forbidden!' } },
      })
    );

    await act(async () => {
      render(
        <PopoverContent entityFQN="Mock.Tag_1" entityType={EntityType.TAG} />
      );
    });

    expect(
      await screen.findByTestId('context-card-no-access')
    ).toBeInTheDocument();
    expect(screen.getByTestId('context-card-title')).toHaveTextContent('Tag_1');
    expect(screen.queryByTestId('context-card-description')).toBeNull();
  });

  it('opens the card on hover and closes it on leave', async () => {
    render(
      <EntityPopOverCard
        entityFQN={MOCK_TAG_ENCODED_FQN}
        entityType={EntityType.TAG}>
        <div data-testid="popover-container">Test_Popover</div>
      </EntityPopOverCard>
    );

    expect(screen.queryByTestId('context-card')).toBeNull();

    fireEvent.mouseMove(document);
    fireEvent.mouseEnter(screen.getByTestId('popover-container'));

    const card = await screen.findByTestId('context-card');

    expect(card).toHaveAttribute('data-family', 'governance');

    fireEvent.mouseLeave(screen.getByTestId('popover-container'));

    await waitFor(() =>
      expect(screen.queryByTestId('context-card')).toBeNull()
    );
  });

  it('EntityPopoverCard should call tags api if entity type is tag card', async () => {
    const mockTagAPI = getTagByFqn as jest.Mock;

    await act(async () => {
      render(
        <PopoverContent
          entityFQN={MOCK_TAG_ENCODED_FQN}
          entityType={EntityType.TAG}
        />
      );
    });

    await waitFor(() => expect(mockTagAPI).toHaveBeenCalled());

    expect(mockTagAPI.mock.calls[0][0]).toBe(MOCK_TAG_ENCODED_FQN);
  });

  it('reuses the cached entity when the same card opens again', async () => {
    (getTagByFqn as jest.Mock).mockImplementation(() =>
      Promise.resolve(MOCK_TAG_DATA)
    );

    const first = render(
      <PopoverContent entityFQN="Mock.Tag_1" entityType={EntityType.TAG} />
    );
    await screen.findByText(MOCK_TAG_DATA.name, {
      selector: '[data-testid="context-card-title"]',
    });
    first.unmount();

    render(
      <PopoverContent entityFQN="Mock.Tag_1" entityType={EntityType.TAG} />
    );

    expect(screen.getByTestId('context-card-title')).toHaveTextContent(
      MOCK_TAG_DATA.name
    );
    expect(getTagByFqn).toHaveBeenCalledTimes(1);
  });

  describe('table card', () => {
    const TABLE_FQN = 'sample_data.ecommerce_db.shopify.dim_address';
    const TABLE = {
      id: 'table-id',
      name: 'dim_address',
      fullyQualifiedName: TABLE_FQN,
      description: 'One row per customer shipping address.',
      columns: [],
      owners: [
        { id: 'owner-1', type: 'user', name: 'aaron', displayName: 'Aaron' },
      ],
      tags: [],
      testSuite: { id: 'suite-1', type: 'testSuite' },
    };

    it('asks for the fields its config names, and the latest profile and test summary', async () => {
      (getTableDetailsByFQN as jest.Mock).mockResolvedValueOnce(TABLE);
      (getLatestTableProfileByFqn as jest.Mock).mockResolvedValueOnce({
        profile: { rowCount: 14200, columnCount: 12, timestamp: Date.now() },
      });
      (getTestCaseExecutionSummary as jest.Mock).mockResolvedValueOnce({
        total: 3,
        success: 1,
        failed: 2,
      });

      render(
        <PopoverContent entityFQN={TABLE_FQN} entityType={EntityType.TABLE} />
      );

      expect(
        await screen.findByText('label.tests-failing-count')
      ).toBeInTheDocument();
      expect(getTableDetailsByFQN).toHaveBeenCalledWith(TABLE_FQN, {
        fields: 'owners,tags,domains,testSuite',
      });
      expect(getLatestTableProfileByFqn).toHaveBeenCalledWith(TABLE_FQN);
      expect(getTestCaseExecutionSummary).toHaveBeenCalledWith('suite-1');
      expect(screen.getByTestId('context-card-status-dot')).toHaveAttribute(
        'data-status',
        'error'
      );
      expect(screen.getByTestId('context-card-row-owners')).toHaveTextContent(
        'Aaron'
      );
      expect(
        screen
          .getAllByTestId('context-card-pill')
          .map((pill) => pill.textContent)
      ).toEqual(
        expect.arrayContaining([expect.stringContaining('label.row-plural')])
      );
    });

    it('shows the most severe open incident in a strip below the card', async () => {
      const assigned = {
        testCaseResolutionStatusType: 'Assigned',
        severity: 'Severity3',
        timestamp: 1,
        testCaseResolutionStatusDetails: {
          assignee: {
            id: 'u1',
            type: 'user',
            name: 'aaron',
            displayName: 'Aaron',
          },
        },
      };
      (getTableDetailsByFQN as jest.Mock).mockResolvedValueOnce(TABLE);
      (getListTestCaseIncidentStatusFromSearch as jest.Mock).mockImplementation(
        ({ testCaseResolutionStatusType }) =>
          Promise.resolve({
            data: testCaseResolutionStatusType === 'Assigned' ? [assigned] : [],
          })
      );

      // The strip renders into the card's frame, so it needs the card root.
      render(
        <ContextCard family="data">
          <PopoverContent entityFQN={TABLE_FQN} entityType={EntityType.TABLE} />
        </ContextCard>
      );

      // getEntityName is mocked in this file, so the assignee's name is
      // covered by hoverCard.utils.test.ts instead.
      expect(await screen.findByTestId('context-card-strip')).toHaveTextContent(
        'label.incident · label.assigned · label.severity 3'
      );
      // One request per open status, so resolved incidents never use up the limit.
      expect(
        (getListTestCaseIncidentStatusFromSearch as jest.Mock).mock.calls.map(
          ([params]) => params
        )
      ).toEqual(
        ['New', 'Ack', 'Assigned'].map((testCaseResolutionStatusType) => ({
          latest: true,
          originEntityFQN: TABLE_FQN,
          testCaseResolutionStatusType,
          limit: 50,
        }))
      );
    });

    it('shows -- for a live fact that fails, never 0', async () => {
      (getTableDetailsByFQN as jest.Mock).mockResolvedValueOnce({
        ...TABLE,
        testSuite: undefined,
      });
      (getLatestTableProfileByFqn as jest.Mock).mockRejectedValueOnce({
        response: { status: 500 },
      });

      render(
        <PopoverContent entityFQN={TABLE_FQN} entityType={EntityType.TABLE} />
      );

      await waitFor(() =>
        expect(screen.queryByTestId('context-card-pill-skeleton')).toBeNull()
      );
      const values = screen.getAllByTestId('context-card-pill-value');

      // The card shows "--"; why it failed is screen-reader text, not a tooltip.
      expect(values.map((value) => value.firstChild?.textContent)).toEqual([
        '--',
        '--',
        '--',
      ]);
      expect(values[0].querySelector('.tw\\:sr-only')).toHaveTextContent(
        'message.hover-card-fact-unavailable'
      );
      expect(getTestCaseExecutionSummary).not.toHaveBeenCalled();
      expect(screen.queryByTestId('context-card-status')).toBeNull();
    });

    it('shows a deleted table as Deleted, over its test status', async () => {
      (getTableDetailsByFQN as jest.Mock).mockResolvedValueOnce({
        ...TABLE,
        deleted: true,
        updatedAt: Date.now() - 60_000,
      });
      (getTestCaseExecutionSummary as jest.Mock).mockResolvedValueOnce({
        failed: 2,
      });

      render(
        <PopoverContent entityFQN={TABLE_FQN} entityType={EntityType.TABLE} />
      );

      const dot = await screen.findByTestId('context-card-status-dot');

      expect(dot).toHaveAttribute('data-status', 'deleted');

      await waitFor(() =>
        expect(getTestCaseExecutionSummary).toHaveBeenCalled()
      );

      expect(screen.getByTestId('context-card-status-dot')).toHaveAttribute(
        'data-status',
        'deleted'
      );
    });
  });

  it('EntityPopoverCard should call bot API if entity type is BOT', async () => {
    const mockBotFQN = 'test-bot';

    await act(async () => {
      render(
        <PopoverContent entityFQN={mockBotFQN} entityType={EntityType.BOT} />
      );
    });

    await waitFor(() =>
      expect(getBotByName).toHaveBeenCalledWith(mockBotFQN, {
        fields: 'botUser',
        include: 'all',
      })
    );
  });

  it('EntityPopoverCard should call alerts API if entity type is EVENT_SUBSCRIPTION', async () => {
    const mockAlertFQN = 'test-alert';

    await act(async () => {
      render(
        <PopoverContent
          entityFQN={mockAlertFQN}
          entityType={EntityType.EVENT_SUBSCRIPTION}
        />
      );
    });

    await waitFor(() =>
      expect(getAlertsFromName).toHaveBeenCalledWith(mockAlertFQN, {
        fields: 'filteringRules',
      })
    );
  });

  it('EntityPopoverCard should call bot API and return the entity', async () => {
    const mockBotFQN = 'test-bot';
    const mockBotData = { id: 'bot-id', name: 'test-bot' };

    (getBotByName as jest.Mock).mockImplementationOnce(() =>
      Promise.resolve(mockBotData)
    );

    await act(async () => {
      render(
        <PopoverContent entityFQN={mockBotFQN} entityType={EntityType.BOT} />
      );
    });

    await waitFor(() =>
      expect(getBotByName).toHaveBeenCalledWith(mockBotFQN, {
        fields: 'botUser',
        include: 'all',
      })
    );
  });

  it('EntityPopoverCard should call alerts API and return the entity', async () => {
    const mockAlertFQN = 'test-alert';
    const mockAlertData = { id: 'alert-id', name: 'test-alert' };

    (getAlertsFromName as jest.Mock).mockImplementationOnce(() =>
      Promise.resolve(mockAlertData)
    );

    await act(async () => {
      render(
        <PopoverContent
          entityFQN={mockAlertFQN}
          entityType={EntityType.EVENT_SUBSCRIPTION}
        />
      );
    });

    await waitFor(() =>
      expect(getAlertsFromName).toHaveBeenCalledWith(mockAlertFQN, {
        fields: 'filteringRules',
      })
    );
  });

  it('EntityPopoverCard should call role API if entity type is ROLE', async () => {
    const mockRoleFQN = 'test-role';

    await act(async () => {
      render(
        <PopoverContent entityFQN={mockRoleFQN} entityType={EntityType.ROLE} />
      );
    });

    await waitFor(() =>
      expect(getRoleByName).toHaveBeenCalledWith(mockRoleFQN, 'policies,teams')
    );
  });

  it('EntityPopoverCard should call role API and return the entity', async () => {
    const mockRoleFQN = 'test-role';
    const mockRoleData = { id: 'role-id', name: 'test-role' };

    (getRoleByName as jest.Mock).mockImplementationOnce(() =>
      Promise.resolve(mockRoleData)
    );

    await act(async () => {
      render(
        <PopoverContent entityFQN={mockRoleFQN} entityType={EntityType.ROLE} />
      );
    });

    await waitFor(() =>
      expect(getRoleByName).toHaveBeenCalledWith(mockRoleFQN, 'policies,teams')
    );
  });

  it('EntityPopoverCard should call policy API if entity type is POLICY', async () => {
    const mockPolicyFQN = 'test-policy';

    await act(async () => {
      render(
        <PopoverContent
          entityFQN={mockPolicyFQN}
          entityType={EntityType.POLICY}
        />
      );
    });

    await waitFor(() =>
      expect(getPolicyByName).toHaveBeenCalledWith(mockPolicyFQN, 'roles,teams')
    );
  });

  it('EntityPopoverCard should call policy API and return the entity', async () => {
    const mockPolicyFQN = 'test-policy';
    const mockPolicyData = { id: 'policy-id', name: 'test-policy' };

    (getPolicyByName as jest.Mock).mockImplementationOnce(() =>
      Promise.resolve(mockPolicyData)
    );

    await act(async () => {
      render(
        <PopoverContent
          entityFQN={mockPolicyFQN}
          entityType={EntityType.POLICY}
        />
      );
    });

    await waitFor(() =>
      expect(getPolicyByName).toHaveBeenCalledWith(mockPolicyFQN, 'roles,teams')
    );
  });

  it('EntityPopoverCard should call service API for all service types', async () => {
    const serviceTypes = [
      EntityType.DATABASE_SERVICE,
      EntityType.MESSAGING_SERVICE,
      EntityType.DASHBOARD_SERVICE,
      EntityType.PIPELINE_SERVICE,
      EntityType.MLMODEL_SERVICE,
      EntityType.STORAGE_SERVICE,
      EntityType.SEARCH_SERVICE,
      EntityType.API_SERVICE,
      EntityType.SECURITY_SERVICE,
      EntityType.METADATA_SERVICE,
      EntityType.SERVICE,
    ];

    for (const serviceType of serviceTypes) {
      const mockServiceFQN = `test-${serviceType}`;

      await act(async () => {
        render(
          <PopoverContent entityFQN={mockServiceFQN} entityType={serviceType} />
        );
      });

      // The generic `service` type has no card config, so it keeps the shared
      // fetcher; every service kind asks for the card's own fields.
      const expectedCall =
        serviceType === EntityType.SERVICE
          ? [serviceType, mockServiceFQN]
          : [
              ServiceCategoryPlural[
                serviceType as keyof typeof ServiceCategoryPlural
              ],
              mockServiceFQN,
              { fields: 'owners,tags', include: 'all' },
            ];

      await waitFor(() =>
        expect(getServiceByFQN).toHaveBeenCalledWith(...expectedCall)
      );
    }
  });

  it('EntityPopoverCard should call type API if entity type is TYPE', async () => {
    const mockTypeFQN = 'test-type';

    await act(async () => {
      render(
        <PopoverContent entityFQN={mockTypeFQN} entityType={EntityType.TYPE} />
      );
    });

    await waitFor(() => expect(getTypeByFQN).toHaveBeenCalledWith(mockTypeFQN));
  });

  it('EntityPopoverCard should call team API if entity type is TEAM', async () => {
    const mockTeamFQN = 'test-team';

    await act(async () => {
      render(
        <PopoverContent entityFQN={mockTeamFQN} entityType={EntityType.TEAM} />
      );
    });

    await waitFor(() =>
      expect(getTeamByName).toHaveBeenCalledWith(mockTeamFQN, {
        fields: 'userCount,childrenCount,defaultRoles,parents',
        include: 'all',
      })
    );
  });

  it('EntityPopoverCard should call user API if entity type is USER', async () => {
    const mockUserFQN = 'test-user';

    await act(async () => {
      render(
        <PopoverContent entityFQN={mockUserFQN} entityType={EntityType.USER} />
      );
    });

    await waitFor(() =>
      expect(getUserByName).toHaveBeenCalledWith(mockUserFQN, {
        fields: 'teams,roles,personas,defaultPersona,domains,profile',
        include: 'all',
      })
    );
  });

  it('EntityPopoverCard should call test suite API if entity type is TEST_SUITE', async () => {
    const mockTestSuiteFQN = 'test-test-suite';

    await act(async () => {
      render(
        <PopoverContent
          entityFQN={mockTestSuiteFQN}
          entityType={EntityType.TEST_SUITE}
        />
      );
    });

    await waitFor(() =>
      expect(getTestSuiteByName).toHaveBeenCalledWith(mockTestSuiteFQN, {
        fields: 'summary,pipelines',
        include: 'all',
      })
    );
  });

  it('EntityPopoverCard should call KPI API if entity type is KPI', async () => {
    const mockKPIFQN = 'test-kpi';

    await act(async () => {
      render(
        <PopoverContent entityFQN={mockKPIFQN} entityType={EntityType.KPI} />
      );
    });

    await waitFor(() =>
      expect(getKPIByName).toHaveBeenCalledWith(mockKPIFQN, {
        fields: 'kpiResult',
      })
    );
  });

  it('EntityPopoverCard should call search index API if entity type is SEARCH_INDEX', async () => {
    const mockSearchIndexFQN = 'test-search-index';

    await act(async () => {
      render(
        <PopoverContent
          entityFQN={mockSearchIndexFQN}
          entityType={EntityType.SEARCH_INDEX}
        />
      );
    });

    await waitFor(() =>
      expect(getSearchIndexDetailsByFQN).toHaveBeenCalledWith(
        mockSearchIndexFQN,
        { fields: 'owners,tags' }
      )
    );
  });

  it('EntityPopoverCard should call market place application API if entity type is APP_MARKET_PLACE_DEFINITION', async () => {
    const mockAppFQN = 'test-app-market-place';

    await act(async () => {
      render(
        <PopoverContent
          entityFQN={mockAppFQN}
          entityType={EntityType.APP_MARKET_PLACE_DEFINITION}
        />
      );
    });

    await waitFor(() =>
      expect(getMarketPlaceApplicationByFqn).toHaveBeenCalledWith(mockAppFQN)
    );
  });

  it('EntityPopoverCard should call application API if entity type is APPLICATION', async () => {
    const mockAppFQN = 'test-application';

    await act(async () => {
      render(
        <PopoverContent
          entityFQN={mockAppFQN}
          entityType={EntityType.APPLICATION}
        />
      );
    });

    await waitFor(() =>
      expect(getApplicationByName).toHaveBeenCalledWith(mockAppFQN)
    );
  });

  it('EntityPopoverCard should call persona API if entity type is PERSONA', async () => {
    const mockPersonaFQN = 'test-persona';

    await act(async () => {
      render(
        <PopoverContent
          entityFQN={mockPersonaFQN}
          entityType={EntityType.PERSONA}
        />
      );
    });

    await waitFor(() =>
      expect(getPersonaByName).toHaveBeenCalledWith(
        mockPersonaFQN,
        'userCount,domains'
      )
    );
  });

  it('EntityPopoverCard should call ingestion pipeline API if entity type is INGESTION_PIPELINE', async () => {
    const mockIngestionPipelineFQN = 'test-ingestion-pipeline';

    await act(async () => {
      render(
        <PopoverContent
          entityFQN={mockIngestionPipelineFQN}
          entityType={EntityType.INGESTION_PIPELINE}
        />
      );
    });

    await waitFor(() =>
      expect(getIngestionPipelineByFqn).toHaveBeenCalledWith(
        mockIngestionPipelineFQN,
        { fields: 'pipelineStatuses' }
      )
    );
  });

  it('EntityPopoverCard should call contract API if entity type is DATA_CONTRACT', async () => {
    const mockContractFQN = 'test-data-contract';

    await act(async () => {
      render(
        <PopoverContent
          entityFQN={mockContractFQN}
          entityType={EntityType.DATA_CONTRACT}
        />
      );
    });

    await waitFor(() =>
      expect(getContract).toHaveBeenCalledWith(mockContractFQN, {
        fields: 'reviewers',
        include: 'all',
      })
    );
  });

  it('EntityPopoverCard should call query API if entity type is QUERY', async () => {
    const mockQueryFQN = 'test-query';

    await act(async () => {
      render(
        <PopoverContent
          entityFQN={mockQueryFQN}
          entityType={EntityType.QUERY}
        />
      );
    });

    await waitFor(() =>
      expect(getQueryByFqn).toHaveBeenCalledWith(mockQueryFQN, {
        fields: 'owners,tags',
      })
    );
  });

  it('EntityPopoverCard should call API collection API if entity type is API_COLLECTION', async () => {
    const mockApiCollectionFQN = 'test-api-collection';

    await act(async () => {
      render(
        <PopoverContent
          entityFQN={mockApiCollectionFQN}
          entityType={EntityType.API_COLLECTION}
        />
      );
    });

    await waitFor(() =>
      expect(getApiCollectionByFQN).toHaveBeenCalledWith(
        mockApiCollectionFQN,
        expect.any(Object)
      )
    );
  });

  it('EntityPopoverCard should call API endpoint API if entity type is API_ENDPOINT', async () => {
    const mockApiEndpointFQN = 'test-api-endpoint';

    await act(async () => {
      render(
        <PopoverContent
          entityFQN={mockApiEndpointFQN}
          entityType={EntityType.API_ENDPOINT}
        />
      );
    });

    await waitFor(() =>
      expect(getApiEndPointByFQN).toHaveBeenCalledWith(
        mockApiEndpointFQN,
        expect.any(Object)
      )
    );
  });

  it('EntityPopoverCard should call metric API if entity type is METRIC', async () => {
    const mockMetricFQN = 'test-metric';

    await act(async () => {
      render(
        <PopoverContent
          entityFQN={mockMetricFQN}
          entityType={EntityType.METRIC}
        />
      );
    });

    await waitFor(() =>
      expect(getMetricByFqn).toHaveBeenCalledWith(
        mockMetricFQN,
        expect.any(Object)
      )
    );
  });

  it('EntityPopoverCard should call chart API if entity type is CHART', async () => {
    const mockChartFQN = 'test-chart';

    await act(async () => {
      render(
        <PopoverContent
          entityFQN={mockChartFQN}
          entityType={EntityType.CHART}
        />
      );
    });

    await waitFor(() =>
      expect(getChartByFqn).toHaveBeenCalledWith(
        mockChartFQN,
        expect.any(Object)
      )
    );
  });

  it('EntityPopoverCard should call domain API if entity type is DOMAIN', async () => {
    const mockDomainFQN = 'test-domain';

    await act(async () => {
      render(
        <PopoverContent
          entityFQN={mockDomainFQN}
          entityType={EntityType.DOMAIN}
        />
      );
    });

    await waitFor(() =>
      expect(getDomainByName).toHaveBeenCalledWith(mockDomainFQN, {
        fields: 'owners,experts',
      })
    );
  });

  it('EntityPopoverCard should call data product API if entity type is DATA_PRODUCT', async () => {
    const mockDataProductFQN = 'test-data-product';

    await act(async () => {
      render(
        <PopoverContent
          entityFQN={mockDataProductFQN}
          entityType={EntityType.DATA_PRODUCT}
        />
      );
    });

    await waitFor(() =>
      expect(getDataProductByName).toHaveBeenCalledWith(mockDataProductFQN, {
        fields: 'experts,domains',
      })
    );
  });

  it('EntityPopoverCard should call glossary API if entity type is GLOSSARY', async () => {
    const mockGlossaryFQN = 'test-glossary';

    await act(async () => {
      render(
        <PopoverContent
          entityFQN={mockGlossaryFQN}
          entityType={EntityType.GLOSSARY}
        />
      );
    });

    await waitFor(() =>
      expect(getGlossariesByName).toHaveBeenCalledWith(mockGlossaryFQN, {
        fields: 'reviewers,termCount,usageCount',
        include: 'all',
      })
    );
  });

  it('EntityPopoverCard should call glossary term API if entity type is GLOSSARY_TERM', async () => {
    const mockGlossaryTermFQN = 'test-glossary-term';

    await act(async () => {
      render(
        <PopoverContent
          entityFQN={mockGlossaryTermFQN}
          entityType={EntityType.GLOSSARY_TERM}
        />
      );
    });

    await waitFor(() =>
      expect(getGlossaryTermByFQN).toHaveBeenCalledWith(mockGlossaryTermFQN, {
        fields: 'reviewers,usageCount',
        include: 'all',
      })
    );
  });

  it('EntityPopoverCard should call tag and classification APIs with their card fields', async () => {
    await act(async () => {
      render(
        <PopoverContent entityFQN="PII.Sensitive" entityType={EntityType.TAG} />
      );
    });

    await waitFor(() =>
      expect(getTagByFqn).toHaveBeenCalledWith('PII.Sensitive', {
        fields: 'owners,domains,usageCount',
        include: 'all',
      })
    );

    await act(async () => {
      render(
        <PopoverContent
          entityFQN="PII"
          entityType={EntityType.CLASSIFICATION}
        />
      );
    });

    await waitFor(() =>
      expect(getClassificationByName).toHaveBeenCalledWith('PII', {
        fields: 'usageCount,termCount,autoClassificationConfig',
        include: 'all',
      })
    );
  });

  it('EntityPopoverCard should call test case API if entity type is TEST_CASE', async () => {
    const mockTestCaseFQN = 'test-test-case';

    await act(async () => {
      render(
        <PopoverContent
          entityFQN={mockTestCaseFQN}
          entityType={EntityType.TEST_CASE}
        />
      );
    });

    await waitFor(() =>
      expect(getTestCaseByFqn).toHaveBeenCalledWith(mockTestCaseFQN, {
        fields: ['testCaseResult', 'incidentStatus'],
        include: 'all',
      })
    );
  });
});
