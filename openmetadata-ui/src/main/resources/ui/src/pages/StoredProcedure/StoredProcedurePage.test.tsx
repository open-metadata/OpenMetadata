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

import { act, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { GenericTab } from '../../components/Customization/GenericTab/GenericTab';
import PageLayoutV1 from '../../components/PageLayoutV1/PageLayoutV1';
import { ResourceEntity } from '../../enums/permissions.enum';
import { getStoredProceduresByFqn } from '../../rest/storedProceduresAPI';
import { renderWithQueryClient } from '../../test/unit/test-utils';
import { getDerivedPermissionFlags } from '../../utils/PermissionDerivation';
import { STORED_PROCEDURE_DEFAULT_FIELDS } from '../../utils/StoredProceduresUtils';
import StoredProcedurePage from './StoredProcedurePage';

const renderPage = () =>
  renderWithQueryClient(
    <MemoryRouter>
      <StoredProcedurePage />
    </MemoryRouter>
  );

// StoredProcedurePage now fetches its own permission via useEntityPermissions rather than the
// raw PermissionProvider.getEntityPermissionByFqn REST boundary — mock the hook directly
// (TableDetailsPageV1.test.tsx / TagsPage.test.tsx pattern).
const mockUseEntityPermissions = jest.fn();

const setMockPermissions = (
  overrides: Partial<Record<string, boolean>> = {}
) => {
  const permissions = overrides as never;
  mockUseEntityPermissions.mockReturnValue({
    permissions,
    isLoading: false,
    error: null,
    refresh: jest.fn(),
    ...getDerivedPermissionFlags(permissions, false),
  });
};

jest.mock('../../hooks/useEntityPermissions/useEntityPermissions', () => ({
  useEntityPermissions: (...args: unknown[]) =>
    mockUseEntityPermissions(...args),
}));

beforeEach(() => {
  setMockPermissions();
});

jest.mock('../../rest/storedProceduresAPI', () => ({
  getStoredProceduresByFqn: jest.fn().mockImplementation(() =>
    Promise.resolve({
      name: 'test',
      id: '123',
    })
  ),
  addStoredProceduresFollower: jest.fn(),
  patchStoredProceduresDetails: jest.fn(),
  removeStoredProceduresFollower: jest.fn(),
  restoreStoredProcedures: jest.fn(),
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
jest.mock('../../utils/TagsUtils', () => ({
  sortTagsCaseInsensitive: jest.fn(),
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

jest.mock('../../components/Lineage/Lineage.component', () => {
  return jest.fn().mockImplementation(() => <p>testEntityLineageComponent</p>);
});

jest.mock('../../components/PageLayoutV1/PageLayoutV1', () =>
  jest.fn().mockImplementation(({ children }) => <p>{children}</p>)
);

jest.mock(
  '../../components/DataAssets/DataAssetsHeader/DataAssetsHeader.component',
  () => ({
    DataAssetsHeader: jest
      .fn()
      .mockImplementation(() => <p>testDataAssetsHeader</p>),
  })
);

jest.mock('../../components/Lineage/Lineage.component', () => {
  return jest.fn().mockImplementation(() => <p>testEntityLineage</p>);
});

jest.mock('../../components/Database/SchemaEditor/SchemaEditor', () => {
  return jest.fn().mockImplementation(() => <p>testSchemaEditor</p>);
});

jest.mock('../../components/common/TabsLabel/TabsLabel.component', () => {
  return jest.fn().mockImplementation(({ name }) => <p>{name}</p>);
});

jest.mock('../../components/Tag/TagsContainerV2/TagsContainerV2', () => {
  return jest.fn().mockImplementation(() => <p>testTagsContainerV2</p>);
});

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

jest.mock('react-router-dom', () => ({
  ...jest.requireActual('react-router-dom'),
  useParams: jest.fn().mockImplementation(() => ({ fqn: 'fqn', tab: 'code' })),
  useNavigate: jest.fn().mockImplementation(() => jest.fn()),
  useLocation: jest.fn().mockImplementation(() => ({ pathname: 'mockPath' })),
}));

jest.mock('../../components/common/Loader/Loader', () => ({
  __esModule: true,
  default: jest.fn().mockImplementation(() => <>testLoader</>),
  PageLoader: jest
    .fn()
    .mockImplementation(() => <div data-testid="loader">Loader</div>),
}));

jest.mock('../../hoc/LimitWrapper', () => {
  return jest.fn().mockImplementation(({ children }) => <p>{children}</p>);
});

jest.mock('../../components/Customization/GenericTab/GenericTab', () => ({
  GenericTab: jest.fn().mockImplementation(() => <p>GenericTab</p>),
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

jest.mock('../../hooks/useEntityRules', () => ({
  useEntityRules: jest.fn().mockImplementation(() => ({
    entityRules: {
      canAddMultipleUserOwners: true,
      canAddMultipleTeamOwner: true,
    },
  })),
}));

describe('StoredProcedure component', () => {
  it('StoredProcedurePage should fetch permissions', () => {
    renderPage();

    expect(mockUseEntityPermissions).toHaveBeenCalledWith(
      ResourceEntity.STORED_PROCEDURE,
      'fqn'
    );
  });

  it('StoredProcedurePage should not fetch details if permission is there', () => {
    renderPage();

    expect(getStoredProceduresByFqn).not.toHaveBeenCalled();
  });

  it('StoredProcedurePage should fetch details with basic fields', async () => {
    setMockPermissions({ ViewBasic: true });

    await act(async () => {
      renderPage();
    });

    expect(getStoredProceduresByFqn).toHaveBeenCalledWith('fqn', {
      fields: STORED_PROCEDURE_DEFAULT_FIELDS,
      include: 'all',
    });
  });

  it('StoredProcedurePage should fetch details with all the permitted fields', async () => {
    setMockPermissions({ ViewAll: true, ViewBasic: true, ViewUsage: true });

    await act(async () => {
      renderPage();
    });

    expect(getStoredProceduresByFqn).toHaveBeenCalledWith('fqn', {
      fields: STORED_PROCEDURE_DEFAULT_FIELDS,
      include: 'all',
    });
  });

  it('StoredProcedurePage should render permission placeholder if not have required permission', async () => {
    setMockPermissions({ ViewBasic: false });

    await act(async () => {
      renderPage();
    });

    expect(
      await screen.findByTestId(
        /(no-data|permission-error|search-error|create-error|assign-error)-placeholder/
      )
    ).toBeInTheDocument();
  });

  it('StoredProcedurePage should render page for ViewBasic permissions', async () => {
    setMockPermissions({ ViewBasic: true });

    await act(async () => {
      renderPage();
    });

    expect(getStoredProceduresByFqn).toHaveBeenCalledWith('fqn', {
      fields: STORED_PROCEDURE_DEFAULT_FIELDS,
      include: 'all',
    });

    expect(await screen.findByText('testDataAssetsHeader')).toBeInTheDocument();
    expect(await screen.findByText('label.code')).toBeInTheDocument();
    expect(
      await screen.findByText('label.activity-feed-and-task-plural')
    ).toBeInTheDocument();
    expect(await screen.findByText('label.lineage')).toBeInTheDocument();
    expect(
      await screen.findByText('label.custom-property-plural')
    ).toBeInTheDocument();
  });

  it('StoredProcedurePage should render codeTab by default', async () => {
    setMockPermissions({ ViewBasic: true });

    await act(async () => {
      renderPage();
    });

    expect(getStoredProceduresByFqn).toHaveBeenCalledWith('fqn', {
      fields: STORED_PROCEDURE_DEFAULT_FIELDS,
      include: 'all',
    });

    expect(await screen.findByText('GenericTab')).toBeInTheDocument();
    expect(GenericTab).toHaveBeenCalledWith({ type: 'StoredProcedure' }, {});
  });

  it('should pass entity name as pageTitle to PageLayoutV1', async () => {
    const mockStoredProcedureData = {
      name: 'test-stored-procedure',
      id: '123',
    };

    (getStoredProceduresByFqn as jest.Mock).mockImplementationOnce(() =>
      Promise.resolve(mockStoredProcedureData)
    );

    setMockPermissions({ ViewBasic: true });

    await act(async () => {
      renderPage();
    });

    await waitFor(() => {
      expect(PageLayoutV1).toHaveBeenCalledWith(
        expect.objectContaining({
          pageTitle: 'test-stored-procedure',
        }),
        expect.anything()
      );
    });
  });
});
