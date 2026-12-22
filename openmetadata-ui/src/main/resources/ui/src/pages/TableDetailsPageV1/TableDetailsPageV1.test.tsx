/*
 *  Copyright 2023 Collate.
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
import { act, fireEvent, screen, waitFor } from '@testing-library/react';
import { ReactNode } from 'react';
import { MemoryRouter, useParams } from 'react-router-dom';
import TabsLabel from '../../components/common/TabsLabel/TabsLabel.component';
import { useGenericContext } from '../../components/Customization/GenericProvider/GenericContext';
import { GenericTab } from '../../components/Customization/GenericTab/GenericTab';
import { useTestCaseStore } from '../../components/DataQuality/IncidentManager/useTestCase.store';
import PageLayoutV1 from '../../components/PageLayoutV1/PageLayoutV1';
import { OperationPermission } from '../../context/PermissionProvider/PermissionProvider.interface';
import { DetailPageWidgetKeys } from '../../enums/CustomizeDetailPage.enum';
import { EntityTabs, EntityType } from '../../enums/entity.enum';
import { ResourceEntity } from '../../enums/permissions.enum';
import { TableType } from '../../generated/entity/data/table';
import {
  Access,
  Permission,
} from '../../generated/entity/policies/accessControl/resourcePermission';
import { getListTestCaseIncidentStatus } from '../../rest/incidentManagerAPI';
import { getDataQualityLineage } from '../../rest/lineageAPI';
import { getResourcePermission } from '../../rest/permissionAPI';
import { getQueriesList } from '../../rest/queryAPI';
import { getTableDetailsByFQN } from '../../rest/tableAPI';
import { getListTestCaseBySearch } from '../../rest/testAPI';
import { renderWithQueryClient } from '../../test/unit/test-utils';
import { getDerivedPermissionFlags } from '../../utils/PermissionDerivation';
import tableClassBase from '../../utils/TableClassBase';
// Mocked globally in src/setupTests.js — imported here only to assert on it.
import { showErrorToast } from '../../utils/ToastUtils';
import TableDetailsPageV1 from './TableDetailsPageV1';

const mockNavigate = jest.fn();

const COMMON_API_FIELDS =
  'columns,followers,joins,tags,owners,dataModel,tableConstraints,schemaDefinition,domains,dataProducts,votes,extension';

// The page now reads permissions via useEntityPermissions rather than the raw
// PermissionProvider context, so mocking that hook (instead of the old
// getEntityPermissionByFqn REST boundary) is what drives the page's permission-gated
// behavior in these tests. mockUseEntityPermissions is asserted against directly (see
// "should fetch permissions" below) so it needs a `mock`-prefixed name to be usable inside
// the (hoisted) jest.mock factory below.
const mockUseEntityPermissions = jest.fn();

/**
 * Configures the mocked useEntityPermissions hook to return the flags derived from a raw
 * OperationPermission object — mirroring the shape tests used to hand to the mocked
 * getEntityPermissionByFqn, but run through the real {@link getDerivedPermissionFlags} so
 * the derived flags (e.g. the ViewAll fallback for an unset field-level permission) stay
 * accurate without every test having to hand-compute them.
 *
 * Deliberately does NOT merge `overrides` onto a fully-populated default (e.g.
 * DEFAULT_ENTITY_PERMISSION): getPrioritizedViewPermission/getPrioritizedEditPermission
 * fall back to ViewAll/EditAll only when the field-specific key is truly *absent* (lodash
 * `has()`), not merely `false`. The real backend response (see getOperationPermissions in
 * PermissionsUtils.ts) already omits operations a policy doesn't mention, so a partial
 * object here is the faithful mock, not a shortcut — filling in every key with `false`
 * would silently defeat the fallback (caught a real test failure during this conversion).
 *
 * Uses mockReturnValue rather than mockImplementationOnce because React re-renders can call
 * the hook more than once during a test.
 */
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

// Raw backend answer for GET /permissions/query; decides whether the Queries tab exists.
let mockQueryResourcePermissions: Permission[] = [
  { operation: 'ViewBasic', access: Access.Allow } as Permission,
];

jest.mock('../../rest/permissionAPI', () => ({
  getResourcePermission: jest.fn(() =>
    Promise.resolve({ permissions: mockQueryResourcePermissions })
  ),
}));

jest.mock('../../hooks/useEntityPermissions/useEntityPermissions', () => ({
  useEntityPermissions: (...args: unknown[]) =>
    mockUseEntityPermissions(...args),
}));

jest.mock('../../rest/tableAPI', () => ({
  getTableDetailsByFQN: jest.fn().mockImplementation(() =>
    Promise.resolve({
      name: 'test',
      id: '123',
      columns: [],
    })
  ),
  getTableColumnsByFQN: jest.fn().mockImplementation(() =>
    Promise.resolve({
      data: [],
      paging: { total: 0 },
    })
  ),
  addFollower: jest.fn(),
  patchTableDetails: jest.fn(),
  removeFollower: jest.fn(),
  restoreTable: jest.fn(),
  updateTablesVotes: jest.fn(),
}));

jest.mock('../../rest/testAPI', () => ({
  ...jest.requireActual('../../rest/testAPI'),
  getListTestCaseBySearch: jest
    .fn()
    .mockResolvedValue({ data: [], paging: { total: 0 } }),
}));

jest.mock('../../rest/incidentManagerAPI', () => ({
  ...jest.requireActual('../../rest/incidentManagerAPI'),
  getListTestCaseIncidentStatus: jest
    .fn()
    .mockResolvedValue({ data: [], paging: { total: 0 } }),
}));

jest.mock('../../rest/lineageAPI', () => ({
  ...jest.requireActual('../../rest/lineageAPI'),
  getDataQualityLineage: jest.fn().mockResolvedValue({ nodes: [], edges: [] }),
}));

jest.mock('../../rest/suggestionsAPI', () => ({
  getSuggestionsList: jest.fn().mockImplementation(() => Promise.resolve([])),
}));

jest.mock('../../utils/RecentActivityUtils', () => ({
  ...jest.requireActual('../../utils/RecentActivityUtils'),
  addToRecentViewed: jest.fn(),
}));
jest.mock('../../hooks/useEntityFeedCounts', () => ({
  useEntityFeedCounts: jest.fn().mockReturnValue({
    feedCount: jest.requireActual('../../constants/entity.constants')
      .FEED_COUNT_INITIAL_DATA,
    getEntityFeedCount: jest.fn(),
    handleFeedCount: jest.fn(),
  }),
}));
jest.mock('../../utils/FqnUtils', () => ({
  getPartialNameFromTableFQN: jest.fn().mockImplementation(() => 'fqn'),
  getTableFQNFromColumnFQN: jest.fn(),
}));
jest.mock('../../utils/RouterUtils', () => ({
  getEntityDetailsPath: jest.fn().mockReturnValue('/table/fqn/sample_data'),
  getVersionPath: jest.fn(),
  refreshPage: jest.fn(),
}));
jest.mock('../../utils/TagsUtils', () => ({
  sortTagsCaseInsensitive: jest.fn(),
}));

jest.mock('../../rest/queryAPI', () => ({
  getQueriesList: jest.fn(),
}));

jest.mock(
  '../../components/ActivityFeed/ActivityFeedTab/ActivityFeedTab.component',
  () => ({
    ActivityFeedTab: jest
      .fn()
      .mockImplementation(() => <p>testActivityFeedTab</p>),
  })
);

jest.mock(
  '../../components/ActivityFeed/ActivityThreadPanel/ActivityThreadPanel',
  () => {
    return jest.fn().mockImplementation(() => <p>testActivityThreadPanel</p>);
  }
);

jest.mock('../../components/common/EntityDescription/Description', () => {
  return jest.fn().mockImplementation(() => <p>testDescription</p>);
});
// Distinct sentinel so "skeleton shown" assertions don't collide with other components
// that render data-testid="loader".
jest.mock(
  '../../components/Entity/EntityDetailsPageSkeleton/EntityDetailsPageSkeleton',
  () => {
    return jest.fn().mockImplementation(() => <p>testPermissionSkeleton</p>);
  }
);

jest.mock('../../components/common/QueryViewer/QueryViewer.component', () => {
  return jest.fn().mockImplementation(() => <p>testQueryViewer</p>);
});

jest.mock('../../components/PageLayoutV1/PageLayoutV1', () => {
  return jest.fn().mockImplementation(({ children }) => <p>{children}</p>);
});

jest.mock(
  '../../components/DataAssets/DataAssetsHeader/DataAssetsHeader.component',
  () => ({
    DataAssetsHeader: jest
      .fn()
      .mockImplementation(({ badge, breadcrumbData }) => (
        <div>
          testDataAssetsHeader
          {badge}
          <span data-testid="header-breadcrumb-data">
            {JSON.stringify(breadcrumbData)}
          </span>
        </div>
      )),
  })
);

jest.mock('../../components/Lineage/Lineage/Lineage', () => ({
  Lineage: ({ children }: { children: ReactNode }) => <>{children}</>,
}));

jest.mock('../../components/Lineage/Lineage.component', () => {
  return jest
    .fn()
    .mockImplementation(({ hasEditAccess }: { hasEditAccess: boolean }) => (
      <p data-has-edit-access={String(hasEditAccess)}>testEntityLineage</p>
    ));
});

jest.mock(
  '../../components/Database/SampleDataTable/SampleDataTable.component',
  () => {
    return jest.fn().mockImplementation(() => <p>testSampleDataTable</p>);
  }
);

// Mock removed - TableProfiler component doesn't exist as a single file anymore
// jest.mock(
//   '../../components/Database/Profiler/TableProfiler/TableProfiler',
//   () => {
//     return jest.fn().mockImplementation(() => <p>testTableProfiler</p>);
//   }
// );

jest.mock('../../components/Database/TableQueries/TableQueries', () => {
  return jest.fn().mockImplementation(() => <p>testTableQueries</p>);
});

jest.mock('../../components/common/TabsLabel/TabsLabel.component', () => {
  return jest.fn().mockImplementation(({ name }) => <p>{name}</p>);
});

jest.mock('../../components/Tag/TagsContainerV2/TagsContainerV2', () => {
  return jest.fn().mockImplementation(() => <p>testTagsContainerV2</p>);
});

jest.mock('./FrequentlyJoinedTables/FrequentlyJoinedTables.component', () => ({
  FrequentlyJoinedTables: jest
    .fn()
    .mockImplementation(() => <p>testFrequentlyJoinedTables</p>),
}));

jest.mock('./FrequentlyJoinedTables/FrequentlyJoinedTables.component', () => ({
  FrequentlyJoinedTables: jest
    .fn()
    .mockImplementation(() => <p>testFrequentlyJoinedTables</p>),
}));

jest.mock(
  '../../components/ActivityFeed/ActivityFeedProvider/ActivityFeedProvider',
  () => ({
    useActivityFeedProvider: jest.fn().mockImplementation(() => ({
      postFeed: jest.fn(),
      deleteFeed: jest.fn(),
      updateFeed: jest.fn(),
    })),
    __esModule: true,
    default: 'ActivityFeedProvider',
  })
);

jest.mock(
  '../../components/Suggestions/SuggestionsProvider/SuggestionsProvider',
  () => ({
    useSuggestionsContext: jest.fn().mockImplementation(() => ({
      suggestions: [],
      suggestionsByUser: new Map(),
      selectedUserSuggestions: [],
      entityFqn: 'fqn',
      loading: false,
      allSuggestionsUsers: [],
      onUpdateActiveUser: jest.fn(),
      fetchSuggestions: jest.fn(),
      acceptRejectSuggestion: jest.fn(),
    })),
    __esModule: true,
    default: 'SuggestionsProvider',
  })
);

jest.mock('react-router-dom', () => ({
  ...jest.requireActual('react-router-dom'),
  useParams: jest
    .fn()
    .mockImplementation(() => ({ fqn: 'fqn', tab: 'schema' })),
  useNavigate: jest.fn().mockImplementation(() => mockNavigate),
}));

jest.mock('../../components/common/Loader/Loader', () => ({
  __esModule: true,
  default: jest.fn().mockImplementation(() => <>testLoader</>),
  PageLoader: jest
    .fn()
    .mockImplementation(() => <div data-testid="loader">Loader</div>),
}));

jest.useFakeTimers();

jest.mock('../../hoc/LimitWrapper', () => {
  return jest
    .fn()
    .mockImplementation(({ children }) => <>LimitWrapper{children}</>);
});

jest.mock('../../components/Customization/GenericTab/GenericTab', () => ({
  GenericTab: jest.fn().mockImplementation(() => <>GenericTab</>),
}));

jest.mock(
  '../../context/RuleEnforcementProvider/RuleEnforcementProvider',
  () => ({
    useRuleEnforcementProvider: jest.fn().mockImplementation(() => ({
      fetchRulesForEntity: jest.fn(),
      getRulesForEntity: jest.fn(),
      getEntityRuleValidation: jest.fn(),
    })),
  })
);

describe('TestDetailsPageV1 component', () => {
  beforeEach(() => {
    setMockPermissions();
  });

  it('TableDetailsPageV1 should fetch permissions', () => {
    renderWithQueryClient(
      <MemoryRouter>
        <TableDetailsPageV1 />
      </MemoryRouter>
    );

    expect(mockUseEntityPermissions).toHaveBeenCalledWith(
      ResourceEntity.TABLE,
      'fqn'
    );
  });

  it('TableDetailsPageV1 should not fetch table details if permission is there', () => {
    renderWithQueryClient(
      <MemoryRouter>
        <TableDetailsPageV1 />
      </MemoryRouter>
    );

    expect(getTableDetailsByFQN).not.toHaveBeenCalled();
  });

  // Covers the hand-written (not generated by the recipe's destructure) bits of the
  // conversion: the loading gate and the error-toast effect. These are exactly the pieces
  // a mechanical destructure-swap could get wrong without a test catching it, so every
  // conversion copying this template should carry an equivalent pair.
  describe('permission hook loading/error states', () => {
    it('renders the permission-loading skeleton while isLoading is true', () => {
      setMockPermissions({}, { isLoading: true });

      renderWithQueryClient(
        <MemoryRouter>
          <TableDetailsPageV1 />
        </MemoryRouter>
      );

      expect(screen.getByText('testPermissionSkeleton')).toBeInTheDocument();
      expect(
        screen.queryByText('testDataAssetsHeader')
      ).not.toBeInTheDocument();
    });

    it('shows the permission-fetch error toast when the hook reports an error', async () => {
      setMockPermissions({}, { error: new Error('permission fetch failed') });

      await act(async () => {
        renderWithQueryClient(
          <MemoryRouter>
            <TableDetailsPageV1 />
          </MemoryRouter>
        );
      });

      // t() is globally mocked to the identity function (see src/setupTests.js), so the
      // interpolated `entity` option collapses out and only the outer key survives.
      expect(showErrorToast).toHaveBeenCalledWith(
        'server.fetch-entity-permissions-error'
      );
    });
  });

  // Regression for #35848: a hidden tab in the URL (Knowledge Graph while RDF is
  // off) selected Schema but the provider built its layout from the hidden tab,
  // which has no widgets, so the panel rendered empty.
  it('renders the Schema layout when the URL tab is hidden', async () => {
    setMockPermissions({ ViewBasic: true });
    (useParams as jest.Mock).mockImplementation(() => ({
      fqn: 'fqn',
      tab: EntityTabs.KNOWLEDGE_GRAPH,
    }));
    // Read the layout the real GenericProvider computed, instead of fixed text.
    (GenericTab as jest.Mock).mockImplementation(() => {
      const { layout } = useGenericContext();

      return (
        <div data-testid="generic-tab-layout">
          {layout.map((widget) => widget.i).join(',')}
        </div>
      );
    });

    try {
      await act(async () => {
        renderWithQueryClient(
          <MemoryRouter>
            <TableDetailsPageV1 />
          </MemoryRouter>
        );
      });

      expect(
        await screen.findByText('testDataAssetsHeader')
      ).toBeInTheDocument();
      expect(screen.getByRole('tab', { selected: true })).toHaveTextContent(
        'label.column-plural'
      );
      expect(await screen.findByTestId('generic-tab-layout')).toHaveTextContent(
        DetailPageWidgetKeys.LEFT_PANEL
      );
    } finally {
      (useParams as jest.Mock).mockImplementation(() => ({
        fqn: 'fqn',
        tab: 'schema',
      }));
      (GenericTab as jest.Mock).mockImplementation(() => <>GenericTab</>);
    }
  });

  it('TableDetailsPageV1 should fetch table details with basic fields', async () => {
    setMockPermissions({ ViewBasic: true });

    await act(async () => {
      renderWithQueryClient(
        <MemoryRouter>
          <TableDetailsPageV1 />
        </MemoryRouter>
      );
    });

    expect(getTableDetailsByFQN).toHaveBeenCalledWith('fqn', {
      fields: COMMON_API_FIELDS,
    });
  });

  it('TableDetailsPageV1 should fetch table details with all the permitted fields', async () => {
    setMockPermissions({ ViewAll: true, ViewBasic: true, ViewUsage: true });

    await act(async () => {
      renderWithQueryClient(
        <MemoryRouter>
          <TableDetailsPageV1 />
        </MemoryRouter>
      );
    });

    expect(getTableDetailsByFQN).toHaveBeenCalledWith('fqn', {
      fields: `${COMMON_API_FIELDS},usageSummary,testSuite`,
    });
  });

  it('keeps the entity skeleton, not a spinner, while the table itself is still loading', async () => {
    setMockPermissions({ ViewBasic: true });
    // Never settles, so the page stays on its entity-loading branch.
    (getTableDetailsByFQN as jest.Mock).mockImplementationOnce(
      () => new Promise(() => undefined)
    );

    await act(async () => {
      renderWithQueryClient(
        <MemoryRouter>
          <TableDetailsPageV1 />
        </MemoryRouter>
      );
    });

    expect(screen.getByText('testPermissionSkeleton')).toBeInTheDocument();
    expect(screen.queryByTestId('loader')).not.toBeInTheDocument();
    expect(screen.queryByText('testDataAssetsHeader')).not.toBeInTheDocument();
  });

  it('renders the permission placeholder in place when the table fetch is forbidden', async () => {
    setMockPermissions({ ViewBasic: true });
    (getTableDetailsByFQN as jest.Mock).mockImplementationOnce(() =>
      Promise.reject({ response: { status: 403 } })
    );

    await act(async () => {
      renderWithQueryClient(
        <MemoryRouter>
          <TableDetailsPageV1 />
        </MemoryRouter>
      );
    });

    expect(
      await screen.findByTestId('permission-error-placeholder')
    ).toBeInTheDocument();
    expect(screen.queryByTestId('no-data-placeholder')).not.toBeInTheDocument();
    expect(mockNavigate).not.toHaveBeenCalledWith('/403', { replace: true });
  });

  it('TableDetailsPageV1 should render page for ViewBasic permissions', async () => {
    setMockPermissions({ ViewBasic: true });

    await act(async () => {
      renderWithQueryClient(
        <MemoryRouter>
          <TableDetailsPageV1 />
        </MemoryRouter>
      );
    });

    expect(getTableDetailsByFQN).toHaveBeenCalledWith('fqn', {
      fields: COMMON_API_FIELDS,
    });

    expect(await screen.findByText('testDataAssetsHeader')).toBeInTheDocument();
    expect(await screen.findByText('label.column-plural')).toBeInTheDocument();
    expect(
      await screen.findByText('label.activity-feed-and-task-plural')
    ).toBeInTheDocument();
    expect(await screen.findByText('label.sample-data')).toBeInTheDocument();
    expect(await screen.findByText('label.query-plural')).toBeInTheDocument();
    expect(await screen.findByText('label.lineage')).toBeInTheDocument();

    expect(
      await screen.findByText('label.custom-property-plural')
    ).toBeInTheDocument();
    expect(
      await screen.findByText('label.data-observability')
    ).toBeInTheDocument();
  });

  it('TableDetailsPageV1 should dbt tab if data is present', async () => {
    setMockPermissions({ ViewBasic: true });

    (getTableDetailsByFQN as jest.Mock).mockImplementationOnce(() =>
      Promise.resolve({
        name: 'test',
        id: '123',
        tableFqn: 'fqn',
        dataModel: { sql: 'somequery' },
        columns: [],
      })
    );

    await act(async () => {
      renderWithQueryClient(
        <MemoryRouter>
          <TableDetailsPageV1 />
        </MemoryRouter>
      );
    });

    expect(await screen.findByText('label.dbt-lowercase')).toBeInTheDocument();
    expect(screen.queryByText('label.view-definition')).not.toBeInTheDocument();
  });

  it('TableDetailsPageV1 should dbt tab for rawSql, when sql is empty', async () => {
    setMockPermissions({ ViewBasic: true });

    (getTableDetailsByFQN as jest.Mock).mockImplementationOnce(() =>
      Promise.resolve({
        name: 'test',
        id: '123',
        tableFqn: 'fqn',
        dataModel: { sql: '', rawSql: 'rawSql' },
        columns: [],
      })
    );

    await act(async () => {
      renderWithQueryClient(
        <MemoryRouter>
          <TableDetailsPageV1 />
        </MemoryRouter>
      );
    });

    expect(await screen.findByText('label.dbt-lowercase')).toBeInTheDocument();
    expect(screen.queryByText('label.view-definition')).not.toBeInTheDocument();
  });

  it('TableDetailsPageV1 should dbt tab for rawSql, when there is no sql available', async () => {
    setMockPermissions({ ViewBasic: true });

    (getTableDetailsByFQN as jest.Mock).mockImplementationOnce(() =>
      Promise.resolve({
        name: 'test',
        id: '123',
        tableFqn: 'fqn',
        dataModel: { rawSql: 'rawSql' },
        columns: [],
      })
    );

    await act(async () => {
      renderWithQueryClient(
        <MemoryRouter>
          <TableDetailsPageV1 />
        </MemoryRouter>
      );
    });

    expect(await screen.findByText('label.dbt-lowercase')).toBeInTheDocument();
    expect(screen.queryByText('label.view-definition')).not.toBeInTheDocument();
  });

  it('TableDetailsPageV1 should show dbt tab when path is available without sql', async () => {
    setMockPermissions({ ViewBasic: true });

    (getTableDetailsByFQN as jest.Mock).mockImplementationOnce(() =>
      Promise.resolve({
        name: 'test',
        id: '123',
        tableFqn: 'fqn',
        dataModel: { path: 'data/seeds/my_seed.csv' },
        columns: [],
      })
    );

    await act(async () => {
      renderWithQueryClient(
        <MemoryRouter>
          <TableDetailsPageV1 />
        </MemoryRouter>
      );
    });

    expect(await screen.findByText('label.dbt-lowercase')).toBeInTheDocument();
    expect(screen.queryByText('label.view-definition')).not.toBeInTheDocument();
  });

  it('TableDetailsPageV1 should show dbt tab when dbtSourceProject is available without sql', async () => {
    setMockPermissions({ ViewBasic: true });

    (getTableDetailsByFQN as jest.Mock).mockImplementationOnce(() =>
      Promise.resolve({
        name: 'test',
        id: '123',
        tableFqn: 'fqn',
        dataModel: { dbtSourceProject: 'my_dbt_project' },
        columns: [],
      })
    );

    await act(async () => {
      renderWithQueryClient(
        <MemoryRouter>
          <TableDetailsPageV1 />
        </MemoryRouter>
      );
    });

    expect(await screen.findByText('label.dbt-lowercase')).toBeInTheDocument();
    expect(screen.queryByText('label.view-definition')).not.toBeInTheDocument();
  });

  it('TableDetailsPageV1 should render schema definition tab table type is not view', async () => {
    setMockPermissions({ ViewBasic: true });

    (getTableDetailsByFQN as jest.Mock).mockImplementationOnce(() =>
      Promise.resolve({
        name: 'test',
        id: '123',
        schemaDefinition: 'schemaDefinition query',
        columns: [],
      })
    );

    await act(async () => {
      renderWithQueryClient(
        <MemoryRouter>
          <TableDetailsPageV1 />
        </MemoryRouter>
      );
    });

    // useQuery resolves its promise on a microtask after the initial render — use findByText
    // (waits up to the testing-library default timeout) rather than getByText, which would
    // otherwise race the cache settle. The act-wrapper flushes effects but not the chained
    // promise inside react-query's internal scheduler.
    expect(
      await screen.findByText('label.schema-definition')
    ).toBeInTheDocument();
    expect(screen.queryByText('label.dbt-lowercase')).not.toBeInTheDocument();
  });

  it('TableDetailsPageV1 should render view definition tab if table type is view', async () => {
    setMockPermissions({ ViewBasic: true });

    (getTableDetailsByFQN as jest.Mock).mockImplementationOnce(() =>
      Promise.resolve({
        name: 'test',
        id: '123',
        schemaDefinition: 'viewDefinition query',
        tableType: TableType.View,
        columns: [],
      })
    );

    await act(async () => {
      renderWithQueryClient(
        <MemoryRouter>
          <TableDetailsPageV1 />
        </MemoryRouter>
      );
    });

    expect(
      await screen.findByText('label.view-definition')
    ).toBeInTheDocument();
  });

  it('TableDetailsPageV1 should render schemaTab by default', async () => {
    setMockPermissions({ ViewBasic: true });

    await act(async () => {
      renderWithQueryClient(
        <MemoryRouter>
          <TableDetailsPageV1 />
        </MemoryRouter>
      );
    });

    expect(getTableDetailsByFQN).toHaveBeenCalledWith('fqn', {
      fields: COMMON_API_FIELDS,
    });

    expect(await screen.findByText('GenericTab')).toBeInTheDocument();
    expect(GenericTab).toHaveBeenCalledWith({ type: 'Table' }, {});
  });

  it('should pass entity name as pageTitle to PageLayoutV1', async () => {
    const mockTableData = {
      name: 'test-table',
      id: '123',
      columns: [],
    };

    setMockPermissions({ ViewBasic: true });

    (getTableDetailsByFQN as jest.Mock).mockImplementationOnce(() =>
      Promise.resolve(mockTableData)
    );

    await act(async () => {
      renderWithQueryClient(
        <MemoryRouter>
          <TableDetailsPageV1 />
        </MemoryRouter>
      );
    });

    // Same reason as the schema-definition test above — useQuery's data is available on a
    // subsequent render, not immediately after `act` flushes. waitFor polls until the page
    // re-renders with the resolved title.
    await waitFor(() =>
      expect(PageLayoutV1).toHaveBeenCalledWith(
        expect.objectContaining({
          pageTitle: 'test-table',
        }),
        expect.anything()
      )
    );
  });

  it('should preserve the table suite breadcrumb in the header and tab navigation', async () => {
    const breadcrumbData = [
      {
        name: 'Test Suites',
        url: '/data-quality/test-suites/table-suites',
      },
      {
        name: 'orders',
        url: '/table/service.database.schema.orders/profiler/data-quality',
      },
    ];

    setMockPermissions({ ViewBasic: true });
    mockNavigate.mockClear();

    await act(async () => {
      renderWithQueryClient(
        <MemoryRouter
          initialEntries={[
            {
              pathname: '/table/fqn/profiler/data-quality',
              state: { breadcrumbData },
            },
          ]}>
          <TableDetailsPageV1 />
        </MemoryRouter>
      );
    });

    expect(
      await screen.findByTestId('header-breadcrumb-data')
    ).toHaveTextContent(JSON.stringify(breadcrumbData));

    fireEvent.click(screen.getByText('label.sample-data'));

    expect(mockNavigate).toHaveBeenCalledWith('/table/fqn/sample_data', {
      replace: true,
      state: { breadcrumbData },
    });
  });

  describe('Queries tab count', () => {
    const getQueriesTabProps = () =>
      (TabsLabel as unknown as jest.Mock).mock.calls
        .map(([props]) => props)
        .filter((props) => props?.id === EntityTabs.TABLE_QUERIES);

    const getLatestQueriesTabProps = () => getQueriesTabProps().pop();

    const renderOnSchemaTab = async (
      tablePermissions: Partial<OperationPermission> = {
        ViewBasic: true,
        ViewQueries: true,
      }
    ) => {
      setMockPermissions(tablePermissions);

      await act(async () => {
        renderWithQueryClient(
          <MemoryRouter>
            <TableDetailsPageV1 />
          </MemoryRouter>
        );
      });
    };

    beforeEach(() => {
      (TabsLabel as unknown as jest.Mock).mockClear();
      (getQueriesList as jest.Mock).mockClear();
      mockQueryResourcePermissions = [
        { operation: 'ViewBasic', access: Access.Allow } as Permission,
      ];
    });

    const setQueryResourceAccess = (access: Record<string, Access>) => {
      mockQueryResourcePermissions = Object.entries(access).map(
        ([operation, value]) => ({ operation, access: value } as Permission)
      );
    };

    it('should hold the page skeleton until the Query permission resolves', async () => {
      (getResourcePermission as jest.Mock).mockImplementationOnce(
        () => new Promise(() => undefined)
      );

      await renderOnSchemaTab();

      expect(screen.getByText('testPermissionSkeleton')).toBeInTheDocument();
      expect(getQueriesTabProps()).toHaveLength(0);
      expect(getQueriesList).not.toHaveBeenCalled();
    });

    it('should hide the Queries tab and skip the count when the Query resource is denied', async () => {
      setQueryResourceAccess({ ViewAll: Access.Allow, ViewBasic: Access.Deny });
      (getQueriesList as jest.Mock).mockResolvedValue({ paging: { total: 7 } });

      await renderOnSchemaTab();

      expect(await screen.findByText('label.sample-data')).toBeInTheDocument();
      expect(getQueriesList).not.toHaveBeenCalled();
      expect(getQueriesTabProps()).toHaveLength(0);
    });

    it('should show the Queries tab when Query view access comes from ViewAll alone', async () => {
      setQueryResourceAccess({ ViewAll: Access.Allow });
      (getQueriesList as jest.Mock).mockResolvedValue({ paging: { total: 2 } });

      await renderOnSchemaTab();

      await waitFor(() =>
        expect(getLatestQueriesTabProps()).toEqual(
          expect.objectContaining({ count: 2, isLoading: false })
        )
      );
    });

    it('should show the Queries tab when Query view access is conditional', async () => {
      setQueryResourceAccess({ ViewBasic: Access.ConditionalAllow });
      (getQueriesList as jest.Mock).mockResolvedValue({ paging: { total: 3 } });

      await renderOnSchemaTab();

      await waitFor(() =>
        expect(getLatestQueriesTabProps()).toEqual(
          expect.objectContaining({ count: 3, isLoading: false })
        )
      );
    });

    it('should keep the Queries tab but skip the count without table ViewQueries', async () => {
      (getQueriesList as jest.Mock).mockResolvedValue({ paging: { total: 7 } });

      await renderOnSchemaTab({ ViewBasic: true, ViewQueries: false });

      await waitFor(() => expect(getQueriesTabProps()).not.toHaveLength(0));

      expect(getQueriesList).not.toHaveBeenCalled();
    });

    it('should fetch the count on mount without activating the Queries tab', async () => {
      (getQueriesList as jest.Mock).mockResolvedValue({
        paging: { total: 7 },
      });

      await renderOnSchemaTab();

      // tableDetails resolves on a later render, so the count query starts after the act
      // flush — poll rather than asserting synchronously.
      await waitFor(() =>
        expect(getQueriesList).toHaveBeenCalledWith({
          limit: 0,
          entityId: '123',
        })
      );

      await waitFor(() =>
        expect(getLatestQueriesTabProps()).toEqual(
          expect.objectContaining({ count: 7, isLoading: false })
        )
      );
    });

    it('should render the skeleton instead of a count while the request is in flight', async () => {
      let resolveCount: (value: { paging: { total: number } }) => void = (
        _value
      ) => undefined;
      (getQueriesList as jest.Mock).mockImplementation(
        () =>
          new Promise((resolve) => {
            resolveCount = resolve;
          })
      );

      await renderOnSchemaTab();

      await waitFor(() => expect(getQueriesList).toHaveBeenCalled());

      // Every render so far, not just the latest — one frame with isLoading false is the
      // 0 flash this guards against.
      expect(getQueriesTabProps()).not.toHaveLength(0);
      expect(
        getQueriesTabProps().every((props) => props.isLoading)
      ).toBeTruthy();

      await act(async () => {
        resolveCount({ paging: { total: 7 } });
      });

      await waitFor(() =>
        expect(getLatestQueriesTabProps()).toEqual(
          expect.objectContaining({ count: 7, isLoading: false })
        )
      );
    });

    it('should fall back to 0 when the count request fails', async () => {
      (getQueriesList as jest.Mock).mockRejectedValue(new Error('failed'));

      await renderOnSchemaTab();

      await waitFor(() => expect(getQueriesList).toHaveBeenCalled());

      await waitFor(() =>
        expect(getLatestQueriesTabProps()).toEqual(
          expect.objectContaining({ count: 0, isLoading: false })
        )
      );
    });
  });
});

describe('TableDetailsPageV1 data quality indicator', () => {
  let alertGate: jest.SpyInstance;

  const renderPage = async () => {
    await act(async () => {
      renderWithQueryClient(
        <MemoryRouter>
          <TableDetailsPageV1 />
        </MemoryRouter>
      );
    });
  };

  const openCard = () => {
    // Establish pointer modality so react-aria accepts hover events.
    fireEvent.mouseMove(document);
    fireEvent.mouseEnter(
      screen.getByTestId('dq-indicator').parentElement as HTMLElement,
      { pointerType: 'mouse' }
    );
    act(() => {
      jest.advanceTimersByTime(300);
    });
  };

  const incidentOn = (testCaseId: string) => ({
    testCaseReference: { id: testCaseId, type: 'testCase' },
  });

  beforeEach(() => {
    setMockPermissions({ ViewAll: true });
    alertGate = jest
      .spyOn(tableClassBase, 'getAlertEnableStatus')
      .mockReturnValue(true);
    (getTableDetailsByFQN as jest.Mock).mockResolvedValue({
      name: 'test',
      id: '123',
      columns: [],
      fullyQualifiedName: 'fqn',
    });
    (getListTestCaseBySearch as jest.Mock).mockResolvedValue({
      data: [],
      paging: { total: 0 },
    });
    (getListTestCaseIncidentStatus as jest.Mock).mockResolvedValue({
      data: [],
      paging: { total: 0 },
    });
    (getDataQualityLineage as jest.Mock).mockResolvedValue({
      nodes: [],
      edges: [],
    });
    useTestCaseStore.getState().setDqLineageData(undefined);
  });

  afterEach(() => {
    alertGate.mockRestore();
  });

  it('counts failing tests from paging.total, not the returned page', async () => {
    (getListTestCaseBySearch as jest.Mock).mockResolvedValue({
      data: [{ id: 'failing-1' }],
      paging: { total: 3 },
    });

    await renderPage();

    expect(await screen.findByTestId('dq-indicator')).toHaveAttribute(
      'data-level',
      'failing'
    );

    openCard();

    expect(
      screen.getByText('message.dq-failing-tests-description-plural')
    ).toBeInTheDocument();
  });

  it('does not count an open incident on a currently failing test again', async () => {
    (getListTestCaseBySearch as jest.Mock).mockResolvedValue({
      data: [{ id: 'failing-1' }],
      paging: { total: 1 },
    });
    (getListTestCaseIncidentStatus as jest.Mock).mockResolvedValue({
      data: [incidentOn('failing-1')],
      paging: { total: 1 },
    });

    await renderPage();

    const indicator = await screen.findByTestId('dq-indicator');

    expect(indicator).toHaveAttribute('data-level', 'failing');
    expect(indicator).toHaveAttribute(
      'aria-label',
      'label.data-quality-test-failing'
    );
  });

  it('stays amber for an open incident when the other calls fail', async () => {
    (getListTestCaseBySearch as jest.Mock).mockRejectedValue(
      new Error('search failed')
    );
    (getDataQualityLineage as jest.Mock).mockRejectedValue(
      new Error('lineage failed')
    );
    (getListTestCaseIncidentStatus as jest.Mock).mockResolvedValue({
      data: [incidentOn('passing-1')],
      paging: { total: 1 },
    });

    await renderPage();

    expect(await screen.findByTestId('dq-indicator')).toHaveAttribute(
      'data-level',
      'incident'
    );
    expect(useTestCaseStore.getState().dqLineageData).toBeUndefined();
  });

  it('skips the incidents request without ViewTests permission', async () => {
    setMockPermissions({ ViewBasic: true });
    (getListTestCaseIncidentStatus as jest.Mock).mockResolvedValue({
      data: [incidentOn('passing-1')],
      paging: { total: 1 },
    });

    await renderPage();

    await waitFor(() =>
      expect(getDataQualityLineage).toHaveBeenCalledWith(
        expect.any(String),
        { upstreamDepth: 1, type: EntityType.TABLE },
        undefined,
        undefined,
        undefined
      )
    );

    expect(getListTestCaseIncidentStatus).not.toHaveBeenCalled();
    expect(screen.queryByTestId('dq-indicator')).not.toBeInTheDocument();
  });

  it('shows the upstream state and stores the lineage response', async () => {
    const lineage = {
      nodes: [{ fullyQualifiedName: 'fqn' }, { fullyQualifiedName: 'raw' }],
      edges: [],
    };
    (getDataQualityLineage as jest.Mock).mockResolvedValue(lineage);

    await renderPage();

    expect(await screen.findByTestId('dq-indicator')).toHaveAttribute(
      'data-level',
      'upstream'
    );
    expect(useTestCaseStore.getState().dqLineageData).toEqual(lineage);
  });

  // The page is not remounted between tables, so the next table's header renders while its
  // own counts are still in flight.
  it("does not show the previous table's indicator on the next table", async () => {
    (getTableDetailsByFQN as jest.Mock).mockImplementation((fqn: string) =>
      Promise.resolve({
        name: fqn,
        id: fqn,
        columns: [],
        fullyQualifiedName: fqn,
      })
    );
    (getListTestCaseBySearch as jest.Mock)
      .mockResolvedValueOnce({
        data: [{ id: 'failing-1' }],
        paging: { total: 1 },
      })
      .mockReturnValueOnce(new Promise(() => undefined));

    try {
      const { rerender } = renderWithQueryClient(
        <MemoryRouter>
          <TableDetailsPageV1 />
        </MemoryRouter>
      );

      expect(await screen.findByTestId('dq-indicator')).toHaveAttribute(
        'data-level',
        'failing'
      );

      (useParams as jest.Mock).mockImplementation(() => ({
        fqn: 'orders',
        tab: 'schema',
      }));
      rerender(
        <MemoryRouter>
          <TableDetailsPageV1 />
        </MemoryRouter>
      );

      await waitFor(() =>
        expect(getListTestCaseBySearch).toHaveBeenCalledWith(
          expect.objectContaining({
            entityLink: expect.stringContaining('orders'),
          })
        )
      );

      expect(screen.getByText('testDataAssetsHeader')).toBeInTheDocument();
      expect(screen.queryByTestId('dq-indicator')).not.toBeInTheDocument();
    } finally {
      (useParams as jest.Mock).mockImplementation(() => ({
        fqn: 'fqn',
        tab: 'schema',
      }));
    }
  });

  it('renders no indicator and skips the requests when alerts are disabled', async () => {
    alertGate.mockReturnValue(false);
    (getListTestCaseBySearch as jest.Mock).mockClear();

    await renderPage();

    expect(await screen.findByText('testDataAssetsHeader')).toBeInTheDocument();
    expect(screen.queryByTestId('dq-indicator')).not.toBeInTheDocument();
    expect(getListTestCaseBySearch).not.toHaveBeenCalled();
  });

  // Regression: the page component instance persists across table navigation (the
  // router has no key on TableDetailsPageV1), so dqIndicatorCounts state survives a
  // route change. Without a reset on entity change the previous table's badge paints
  // on the new table's header until the new table's three DQ API calls resolve.
  it('resets the DQ badge on table change so the previous table counts do not bleed into the new table', async () => {
    // Per-FQN table details so react-query fetches a distinct body for each table,
    // each carrying its own fullyQualifiedName so loadedTableFqn changes on navigation.
    (getTableDetailsByFQN as jest.Mock).mockImplementation((fqn: string) =>
      Promise.resolve({
        name: fqn,
        id: fqn === 'table_a' ? 'id-a' : 'id-b',
        columns: [],
        fullyQualifiedName: fqn,
      })
    );

    // Table A has 3 failing tests — badge paints red/failing.
    (getListTestCaseBySearch as jest.Mock).mockResolvedValue({
      data: [{ id: 'failing-1' }],
      paging: { total: 3 },
    });

    (useParams as jest.Mock).mockImplementation(() => ({
      fqn: 'table_a',
      tab: 'schema',
    }));

    try {
      const { rerender } = renderWithQueryClient(
        <MemoryRouter>
          <TableDetailsPageV1 />
        </MemoryRouter>
      );

      // Table A badge is red/failing.
      expect(await screen.findByTestId('dq-indicator')).toHaveAttribute(
        'data-level',
        'failing'
      );

      // Hold table B's failing-tests response in flight so the badge cannot
      // repaint with table B's (all-zero) data before we assert.
      let resolveTableBDq!: (value: {
        data: unknown[];
        paging: { total: number };
      }) => void;
      (getListTestCaseBySearch as jest.Mock).mockImplementation(
        () =>
          new Promise((resolve) => {
            resolveTableBDq = resolve;
          })
      );

      // Navigate to table B — same component instance, no remount (matches the
      // real router which has no key on TableDetailsPageV1).
      (useParams as jest.Mock).mockImplementation(() => ({
        fqn: 'table_b',
        tab: 'schema',
      }));

      await act(async () => {
        rerender(
          <MemoryRouter>
            <TableDetailsPageV1 />
          </MemoryRouter>
        );
      });

      // Table B's header has rendered (table details resolved), but the DQ badge
      // must not show table A's stale failing counts while table B's fetch is in
      // flight.
      await screen.findByText('testDataAssetsHeader');

      expect(screen.queryByTestId('dq-indicator')).not.toBeInTheDocument();

      // Resolving table B's DQ data (all zero) keeps the badge hidden.
      await act(async () => {
        resolveTableBDq({ data: [], paging: { total: 0 } });
      });

      expect(screen.queryByTestId('dq-indicator')).not.toBeInTheDocument();
    } finally {
      (useParams as jest.Mock).mockImplementation(() => ({
        fqn: 'fqn',
        tab: 'schema',
      }));
    }
  });
});
