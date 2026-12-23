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
import {
  act,
  fireEvent,
  render,
  screen,
  waitFor,
  within,
} from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import { AUTO_PILOT_APP_NAME } from '../../../constants/Applications.constant';
import { HeaderPropertyId } from '../../../constants/EntityHeaderProperties.constants';
import { EntityTabs, EntityType } from '../../../enums/entity.enum';
import { ServiceCategory } from '../../../enums/service.enum';
import {
  Container,
  StorageServiceType,
} from '../../../generated/entity/data/container';
import { ContractExecutionStatus } from '../../../generated/entity/data/dataContract';
import type { Metric } from '../../../generated/entity/data/metric';
import type { Table } from '../../../generated/entity/data/table';
import { DashboardServiceType } from '../../../generated/entity/services/dashboardService';
import { DatabaseServiceType } from '../../../generated/entity/services/databaseService';
import { LabelType, State, TagSource } from '../../../generated/tests/testCase';
import { AssetCertification } from '../../../generated/type/assetCertification';
import { useEntityDataContract } from '../../../hooks/governance/dataContract/useEntityDataContract';
import { useCustomPages } from '../../../hooks/useCustomPages';
import { useEntityPermissions } from '../../../hooks/useEntityPermissions/useEntityPermissions';
import { MOCK_DATA_CONTRACT } from '../../../mocks/DataContract.mock';
import { MOCK_TIER_DATA } from '../../../mocks/TableData.mock';
import { getActiveAnnouncements } from '../../../rest/announcementsAPI';
import { triggerOnDemandApp } from '../../../rest/applicationAPI';
import { getDataQualityLineage } from '../../../rest/lineageAPI';
import { getContainerAncestors } from '../../../rest/storageAPI';
import {
  ExtraInfoLink,
  getDataAssetsHeaderInfo,
} from '../../../utils/DataAssetsHeader.utils';
import { getDataContractStatusIcon } from '../../../utils/DataContract/DataContractUtils';
import {
  DATE_TIME_12_HOUR_FORMAT,
  formatDateTime,
  formatDateTimeLong,
} from '../../../utils/date-time/DateTimeUtils';
import { getDerivedPermissionFlags } from '../../../utils/PermissionDerivation';
import { DEFAULT_ENTITY_PERMISSION } from '../../../utils/PermissionsUtils';
import { getEntityDetailsPath } from '../../../utils/RouterUtils';
import { useRequiredParams } from '../../../utils/useRequiredParams';
import type { IconColorModalProps } from '../../Modals/IconColorModal';
import { DataAssetsHeader } from './DataAssetsHeader.component';
import { DataAssetsHeaderProps } from './DataAssetsHeader.interface';

// Chip styles are looked up through React Query; these tests do not cover
// chip styling and render without a QueryClientProvider.
jest.mock('../../../hooks/governance/domain/useDomainStyles', () => ({
  useDomainStyles: jest.fn().mockReturnValue(new Map()),
}));

jest.mock('../../../hooks/useEntityPermissions/useEntityPermissions', () => ({
  useEntityPermissions: jest.fn(),
}));

beforeEach(() => {
  (useEntityPermissions as jest.Mock).mockReturnValue({
    ...getDerivedPermissionFlags({
      ...DEFAULT_ENTITY_PERMISSION,
      Trigger: true,
    }),
    isLoading: false,
    error: null,
    refresh: jest.fn(),
  });
});

const mockProps = {
  dataAsset: {
    id: 'assets-id',
    name: 'testContainer',
    fullyQualifiedName: 'fullyQualifiedName',
    parent: {
      id: 'id',
      type: 'container',
      fullyQualifiedName: 'fullyQualifiedName',
    },
    service: {
      id: 'service-id',
      name: 's3_storage_sample',
      type: 'storageService',
    },
    serviceType: 'moc service' as StorageServiceType,
  } as Container,
  entityType: EntityType.CONTAINER,
  permissions: DEFAULT_ENTITY_PERMISSION,
  onRestoreDataAsset: jest.fn(),
  onDisplayNameUpdate: jest.fn(),
  onFollowClick: jest.fn(),
  onVersionClick: jest.fn(),
  onTierUpdate: jest.fn(),
  onOwnerUpdate: jest.fn(),
} satisfies DataAssetsHeaderProps;

const mockNavigate = jest.fn();

jest.mock('react-router-dom', () => ({
  ...jest.requireActual('react-router-dom'),
  useNavigate: jest.fn().mockImplementation(() => mockNavigate),
}));

jest.mock('../../../utils/useRequiredParams', () => ({
  useRequiredParams: jest.fn().mockReturnValue({
    serviceCategory: undefined,
  }),
}));

jest.mock('../../../rest/applicationAPI', () => ({
  triggerOnDemandApp: jest.fn().mockImplementation(() => Promise.resolve()),
}));

jest.mock('../../../utils/ServicePureUtils', () => ({
  getEntityTypeFromServiceCategory: jest
    .fn()
    .mockImplementation(() => EntityType.DATABASE_SERVICE),
}));

// The polling itself is covered by useEntityDataContract.test.tsx; here only
// the badge the header draws for the contract it reads.
jest.mock(
  '../../../hooks/governance/dataContract/useEntityDataContract',
  () => ({
    useEntityDataContract: jest.fn().mockReturnValue({ data: undefined }),
  })
);

jest.mock('../../../utils/EntityNameUtils', () => ({
  getEntityName: jest.fn().mockImplementation(() => 'name'),
}));

jest.mock('../../../utils/EntityPureUtils', () => ({
  getEntityFeedLink: jest.fn().mockImplementation(() => 'entityFeedLink'),
}));

jest.mock('../../../utils/EntityVoteUtils', () => ({
  getEntityVoteStatus: jest.fn().mockImplementation(() => 'unVoted'),
}));

jest.mock('../../../utils/DataAssetsHeader.utils', () => ({
  getDataAssetsHeaderInfo: jest.fn().mockImplementation(() => ({
    breadcrumbs: [],
    extraInfo: [],
  })),
  isDataAssetsWithServiceField: jest.fn().mockImplementation(() => true),
  getSourceUpdatedAtProperty: jest.requireActual(
    '../../../utils/DataAssetsHeader.utils'
  ).getSourceUpdatedAtProperty,
  ExtraInfoLabel: jest.requireActual('../../../utils/DataAssetsHeader.utils')
    .ExtraInfoLabel,
  ExtraInfoLink: jest.fn().mockImplementation(({ value, href, newTab }) => {
    const props = {
      href,
      ...(newTab ? { target: '_blank', rel: 'noopener noreferrer' } : {}),
    };

    return <a {...props}>{value}</a>;
  }),
}));

jest.mock('../../common/CertificationTag/CertificationTag', () => {
  return jest.fn().mockImplementation(() => <div>CertificationTag</div>);
});

jest.mock('../../common/HeaderBreadcrumb/HeaderBreadcrumb.component', () =>
  jest.fn().mockImplementation(({ items }) => (
    <div data-testid="breadcrumb">
      {items.map((item: { href?: string; label: string }) =>
        item.href ? (
          <a href={item.href} key={item.label}>
            {item.label}
          </a>
        ) : (
          <span key={item.label}>{item.label}</span>
        )
      )}
    </div>
  ))
);
jest.mock(
  '../../../components/Entity/EntityHeaderTitle/EntityHeaderTitle.component',
  () => {
    return jest
      .fn()
      .mockImplementation(() => <div>EntityHeaderTitle.component</div>);
  }
);
jest.mock('@openmetadata/ui-core-components', () => ({
  ...jest.requireActual('@openmetadata/ui-core-components'),
  Owner: jest.fn().mockImplementation(() => <div>Owner.component</div>),
  ClassificationTag: jest
    .fn()
    .mockImplementation(({ label, href, 'data-testid': testId }) => (
      <a data-testid={testId ?? 'classification-tag'} href={href}>
        {label}
      </a>
    )),
}));

// A function declaration, so it is hoisted above the jest.mock factories that call it.
function mockPicker(name: string) {
  return jest
    .fn()
    .mockImplementation(({ children }) => (
      <div data-testid={name}>{children}</div>
    ));
}

jest.mock(
  '../../../components/common/UserTeamSelectableList/UserTeamSelectableList.component',
  () => ({ UserTeamSelectableList: mockPicker('owner-picker') })
);
jest.mock(
  '../../../components/common/DomainSelectableList/DomainSelectableList.component',
  () => mockPicker('domain-picker')
);
jest.mock('../../Certification/Certification.component', () =>
  mockPicker('certification-picker')
);
jest.mock('../../../components/common/TierCard/TierCard', () =>
  jest.fn().mockImplementation(({ children }) => (
    <div>
      TierCard.component
      <div>{children}</div>
    </div>
  ))
);

// Captures the `editDisplayNamePermission` prop directly instead of rendering an opaque
// div — needed to assert the rename affordance stays ungated on soft-deleted entities
// (behavior parity with base commit 9cf866cd23: `permissions?.EditAll ||
// permissions?.EditDisplayName`, unconditional, never gated by `deleted`).
jest.mock(
  '../../../components/common/EntityPageInfos/ManageButton/ManageButton',
  () =>
    jest
      .fn()
      .mockImplementation(
        ({
          editDisplayNamePermission,
        }: {
          editDisplayNamePermission?: boolean;
        }) => (
          <div
            data-edit-display-name-permission={String(
              Boolean(editDisplayNamePermission)
            )}
            data-testid="manage-button">
            ManageButton.component
          </div>
        )
      )
);
// `onItemClick` exposed as a clickable trigger (not just an opaque div) so tests can drive the
// drawer open through the *widget* path — the reachable path for a deleted entity, since
// ManageButton's announcement menu item is independently gated on `!deleted` inside
// ManageButton itself (ManageButton.tsx), regardless of the `onAnnouncementClick` value
// DataAssetsHeader passes in. The widget lost its View all button when the banner replaced
// the list, so the announcement itself is now what opens the drawer.
jest.mock(
  '../../../components/common/AnnouncementsWidget/AnnouncementsWidgetV3Body.component',
  () =>
    jest
      .fn()
      .mockImplementation(({ onItemClick }: { onItemClick?: () => void }) => (
        <button data-testid="announcements-widget-item" onClick={onItemClick}>
          AnnouncementsWidgetV3Body.component
        </button>
      ))
);
jest.mock('../../../rest/announcementsAPI', () => ({
  getActiveAnnouncements: jest.fn().mockResolvedValue({ data: [] }),
}));
// Captures the `createPermission` prop directly instead of rendering an opaque div — needed
// to assert `createPermission` stays ungated on soft-deleted entities (behavior parity with
// base commit 9cf866cd23: `createPermission={permissions?.EditAll}`, unconditional, never
// gated by `deleted`).
jest.mock(
  '../../../components/common/EntityPageInfos/AnnouncementDrawer/AnnouncementDrawer',
  () =>
    jest
      .fn()
      .mockImplementation(
        ({
          createPermission,
          onClose,
        }: {
          createPermission?: boolean;
          onClose: () => void;
        }) => (
          <div
            data-create-permission={String(Boolean(createPermission))}
            data-testid="announcement-drawer">
            <button data-testid="close-announcement-drawer" onClick={onClose}>
              close
            </button>
          </div>
        )
      )
);

jest.mock('../../../rest/storageAPI', () => ({
  getContainerAncestors: jest
    .fn()
    .mockImplementation(() => Promise.resolve([])),
}));

let mockIsAlertSupported = false;
jest.mock('../../../utils/TableClassBase', () => ({
  getAlertEnableStatus: jest
    .fn()
    .mockImplementation(() => mockIsAlertSupported),
  getRequestDataAccessBanner: jest.fn().mockImplementation(() => null),
  getRequestDataAccessButton: jest.fn().mockImplementation(() => null),
}));

jest.mock('../../../hooks/useApplicationStore', () => ({
  useApplicationStore: jest.fn().mockReturnValue({
    currentUser: { id: 'user-1', name: 'test.user' },
  }),
}));

jest.mock('../../../rest/lineageAPI', () => ({
  getDataQualityLineage: jest.fn(),
}));

jest.mock('../../../utils/DataContract/DataContractUtils', () => ({
  getDataContractStatusIcon: jest.fn(),
}));

jest.mock('../../../hooks/useCustomPages', () => ({
  useCustomPages: jest.fn().mockReturnValue({ customizedPage: null }),
}));

jest.mock('../EntityHeaderProperties/useHeaderCustomProperties', () => ({
  useHeaderCustomProperties: jest.fn().mockReturnValue([]),
}));

jest.mock('../../Modals/IconColorModal/IconColorModal', () =>
  jest.fn().mockImplementation(({ onSubmit }: IconColorModalProps) => (
    <div data-testid="icon-color-modal">
      <button
        data-testid="submit-empty-style"
        onClick={() => {
          void onSubmit({ color: '', iconURL: '' });
        }}>
        Submit Empty Style
      </button>
      <button
        data-testid="submit-custom-style"
        onClick={() => {
          void onSubmit({
            color: ' #654321 ',
            iconURL: ' https://example.com/icon.svg ',
          });
        }}>
        Submit Custom Style
      </button>
    </div>
  ))
);

jest.mock('../../../utils/RouterUtils', () => ({
  ...jest.requireActual('../../../utils/RouterUtils'),
  getEntityDetailsPath: jest.fn(),
}));

jest.mock(
  '../../../context/RuleEnforcementProvider/RuleEnforcementProvider',
  () => ({
    useRuleEnforcementProvider: jest.fn().mockImplementation(() => ({
      fetchRulesForEntity: jest.fn(),
      getRulesForEntity: jest.fn(),
      getEntityRuleValidation: jest.fn(),
    })),
  })
);

jest.mock('../../../hooks/useEntityRules', () => ({
  useEntityRules: jest.fn().mockImplementation(() => ({
    entityRules: {
      canAddMultipleUserOwners: true,
      canAddMultipleTeamOwner: true,
    },
  })),
}));

jest.mock('../../../context/PermissionProvider/PermissionProvider', () => ({
  usePermissionProvider: jest.fn().mockImplementation(() => ({
    getEntityPermissionByFqn: jest.fn().mockResolvedValue({}),
    permissions: { task: { Create: true, Delete: false, EditAll: false } },
  })),
}));

describe('ExtraInfoLink component', () => {
  const mockProps = {
    label: 'myLabel',
    value: 'example',
    href: 'http://example.com/',
  };

  it('should not have target and rel attributes when newTab is false (default)', () => {
    const { container } = render(<ExtraInfoLink {...mockProps} />);

    const elm = container.querySelector('a');

    expect(elm).toHaveAttribute('href', mockProps.href);
    expect(elm).not.toHaveAttribute('target');
    expect(elm).not.toHaveAttribute('rel');
  });

  it('should have target and rel attributes when newTab is true', () => {
    const { container } = render(<ExtraInfoLink {...mockProps} newTab />);

    const elm = container.querySelector('a');

    expect(elm).toHaveAttribute('href', mockProps.href);
    expect(elm).toHaveAttribute('target', '_blank');

    const rel = (elm?.getAttribute('rel') || '').split(/\s+/g);

    expect(rel.sort()).toStrictEqual(['noopener', 'noreferrer'].sort());
  });
});

describe('DataAssetsHeader component', () => {
  it('does not render metric type, unit, or granularity in the header', () => {
    const metric: Metric = {
      fullyQualifiedName: 'metric.orders-count',
      id: 'metric-id',
      name: 'orders-count',
    };

    render(
      <DataAssetsHeader
        {...mockProps}
        dataAsset={metric}
        entityType={EntityType.METRIC}
        onMetricUpdate={jest.fn().mockResolvedValue(undefined)}
      />
    );

    expect(screen.queryByTestId('metric-header-info')).not.toBeInTheDocument();
  });

  it('shows when the asset was last updated at its source', async () => {
    const twoHoursAgo = Date.now() - 2 * 60 * 60 * 1000;

    render(
      <DataAssetsHeader
        {...mockProps}
        dataAsset={{
          ...mockProps.dataAsset,
          lifeCycle: { updated: { timestamp: twoHoursAgo } },
        }}
      />
    );

    const metadataRow = within(
      screen.getByTestId('data-asset-header-metadata')
    );
    const sourceUpdated = metadataRow.getByTestId('source-updated-at');

    expect(
      metadataRow.getByText('label.updated-at-source')
    ).toBeInTheDocument();
    expect(sourceUpdated).toHaveTextContent(
      formatDateTimeLong(twoHoursAgo, DATE_TIME_12_HOUR_FORMAT)
    );

    const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });
    // react-aria opens hover tooltips only after it has seen a pointer move.
    fireEvent.mouseMove(document);
    await user.hover(sourceUpdated);

    expect(await screen.findByRole('tooltip')).toHaveTextContent(
      formatDateTime(twoHoursAgo)
    );
  });

  it.each([
    [false, false, false],
    [true, false, true],
    [false, true, true],
  ])(
    'with ViewUsage %s on the customize page %s, shows an empty Usage cell: %s',
    (canViewUsage, isCustomizedView, isShown) => {
      (getDataAssetsHeaderInfo as jest.Mock).mockReturnValueOnce({
        breadcrumbs: [],
        extraInfo: [
          {
            id: HeaderPropertyId.Usage,
            label: 'label.usage',
            isEmpty: true,
            isReadOnly: true,
            content: null,
          },
        ],
      });

      render(
        <DataAssetsHeader
          {...mockProps}
          isCustomizedView={isCustomizedView}
          permissions={{
            ...DEFAULT_ENTITY_PERMISSION,
            ViewUsage: canViewUsage,
          }}
        />
      );

      expect(screen.queryByTestId('header-property-usage') !== null).toBe(
        isShown
      );
    }
  );

  describe('query usage strip', () => {
    const withUsage = {
      ...mockProps.dataAsset,
      usageSummary: {
        date: new Date('2026-12-16'),
        dailyStats: { count: 128 },
        weeklyStats: { count: 842, percentileRank: 68 },
        monthlyStats: { count: 3620 },
      },
    };

    it.each([
      [true, true],
      [false, false],
    ])(
      'on a table with ViewUsage %s, shows the strip: %s',
      (canViewUsage, isShown) => {
        render(
          <DataAssetsHeader
            {...mockProps}
            dataAsset={withUsage as unknown as Table}
            entityType={EntityType.TABLE}
            permissions={{
              ...DEFAULT_ENTITY_PERMISSION,
              ViewUsage: canViewUsage,
            }}
          />
        );

        expect(screen.queryByTestId('table-usage-strip') !== null).toBe(
          isShown
        );
      }
    );

    it('is not shown on an entity that is not a table', () => {
      render(
        <DataAssetsHeader
          {...mockProps}
          dataAsset={withUsage as typeof mockProps.dataAsset}
          permissions={{
            ...DEFAULT_ENTITY_PERMISSION,
            ViewUsage: true,
          }}
        />
      );

      expect(screen.queryByTestId('table-usage-strip')).not.toBeInTheDocument();
    });
  });

  it('shows a dash for the source update time when the source never reported one', () => {
    render(
      <DataAssetsHeader
        {...mockProps}
        dataAsset={{
          ...mockProps.dataAsset,
          lifeCycle: { created: { timestamp: 1743724800000 } },
        }}
      />
    );

    expect(
      screen.getByTestId('header-property-sourceUpdatedAt')
    ).toHaveTextContent('label.updated-at-source--');
    expect(screen.queryByTestId('source-updated-at')).not.toBeInTheDocument();
  });

  it('hides the year-0001 placeholder older ingestion clients stored as the update time', () => {
    render(
      <DataAssetsHeader
        {...mockProps}
        dataAsset={{
          ...mockProps.dataAsset,
          lifeCycle: { updated: { timestamp: -62135596800000 } },
        }}
      />
    );

    expect(screen.queryByTestId('source-updated-at')).not.toBeInTheDocument();
  });

  it('should render an explicitly supplied breadcrumb trail', () => {
    const tableHeaderProps = {
      ...mockProps,
      dataAsset: {
        id: 'table-id',
        name: 'orders',
        fullyQualifiedName: 'service.database.schema.orders',
        columns: [],
      },
      entityType: EntityType.TABLE,
    } as DataAssetsHeaderProps;

    render(
      <DataAssetsHeader
        {...tableHeaderProps}
        breadcrumbData={[
          {
            name: 'Test Suites',
            url: '/data-quality/test-suites/table-suites',
          },
          {
            name: 'orders',
            url: '/table/service.database.schema.orders/profiler/data-quality',
          },
        ]}
      />
    );

    expect(screen.getByRole('link', { name: 'Test Suites' })).toHaveAttribute(
      'href',
      '/data-quality/test-suites/table-suites'
    );
    expect(
      within(screen.getByTestId('breadcrumb')).getByText('orders')
    ).not.toHaveAttribute('href');
    expect(screen.queryByText('name')).not.toBeInTheDocument();
  });

  it('shows "Deleted" instead of the lifecycle status on a soft-deleted metric', () => {
    const metric = {
      id: 'metric-id',
      name: 'revenue',
      fullyQualifiedName: 'revenue',
      entityStatus: 'Approved',
    };
    const { rerender } = render(
      <DataAssetsHeader
        {...mockProps}
        dataAsset={metric as unknown as Container}
        entityType={EntityType.METRIC}
      />
    );

    expect(screen.getByText('Approved')).toBeInTheDocument();

    rerender(
      <DataAssetsHeader
        {...mockProps}
        dataAsset={{ ...metric, deleted: true } as unknown as Container}
        entityType={EntityType.METRIC}
      />
    );

    expect(screen.queryByText('Approved')).not.toBeInTheDocument();
  });

  it('should call getContainerAncestors API on Page load for container assets', () => {
    const mockGetContainerAncestors = getContainerAncestors as jest.Mock;
    render(<DataAssetsHeader {...mockProps} />);

    // The breadcrumb resolution is now a single batched server call against
    // the container's own FQN. The server returns the full ancestor chain.
    expect(mockGetContainerAncestors).toHaveBeenCalledWith(
      mockProps.dataAsset.fullyQualifiedName
    );
    expect(getDataQualityLineage).not.toHaveBeenCalled();
  });

  it('should not call getContainerAncestors API when the container FQN is missing', () => {
    const mockGetContainerAncestors = getContainerAncestors as jest.Mock;
    mockGetContainerAncestors.mockClear();
    render(
      <DataAssetsHeader
        {...mockProps}
        dataAsset={{ ...mockProps.dataAsset, fullyQualifiedName: '' }}
      />
    );

    expect(mockGetContainerAncestors).not.toHaveBeenCalled();
  });

  it('clears stale announcements when navigating to an entity without any', async () => {
    (getActiveAnnouncements as jest.Mock)
      .mockResolvedValueOnce({ data: [{ id: 'announcement-1' }] })
      .mockResolvedValueOnce({ data: [] });

    const { rerender } = render(<DataAssetsHeader {...mockProps} />);

    expect(
      await screen.findByText('AnnouncementsWidgetV3Body.component')
    ).toBeInTheDocument();

    rerender(
      <DataAssetsHeader
        {...mockProps}
        dataAsset={{
          ...mockProps.dataAsset,
          fullyQualifiedName: 'other.fully.qualified.name',
        }}
      />
    );

    await waitFor(() =>
      expect(
        screen.queryByText('AnnouncementsWidgetV3Body.component')
      ).not.toBeInTheDocument()
    );
  });

  it('should resolve the full ancestor chain in a single API call', async () => {
    // Replaces the old recursive behaviour where each ancestor required its
    // own getContainerByName request. We assert the breadcrumb resolution
    // makes exactly one network call regardless of nesting depth.
    const mockGetContainerAncestors = getContainerAncestors as jest.Mock;
    mockGetContainerAncestors.mockClear();
    mockGetContainerAncestors.mockResolvedValue([
      {
        id: 'root-id',
        type: 'container',
        name: 'root',
        displayName: 'Root',
        fullyQualifiedName: 's3.root',
      },
      {
        id: 'mid-id',
        type: 'container',
        name: 'mid',
        displayName: 'Mid',
        fullyQualifiedName: 's3.root.mid',
      },
      {
        id: 'leaf-parent-id',
        type: 'container',
        name: 'leaf_parent',
        displayName: 'Leaf Parent',
        fullyQualifiedName: 's3.root.mid.leaf_parent',
      },
    ]);

    await act(async () => {
      render(
        <DataAssetsHeader
          {...mockProps}
          dataAsset={{
            ...mockProps.dataAsset,
            fullyQualifiedName: 's3.root.mid.leaf_parent.leaf',
          }}
        />
      );
    });

    expect(mockGetContainerAncestors).toHaveBeenCalledTimes(1);
    expect(mockGetContainerAncestors).toHaveBeenCalledWith(
      's3.root.mid.leaf_parent.leaf'
    );
  });

  describe('header properties', () => {
    const headerPropertyIds = () =>
      within(screen.getByTestId('data-asset-header-metadata'))
        .getAllByTestId(/^header-property-/)
        .map((element) => element.dataset.testid);

    afterEach(() => {
      (useCustomPages as jest.Mock).mockReturnValue({ customizedPage: null });
    });

    it('draws the properties the persona pins, in its order', () => {
      (useCustomPages as jest.Mock).mockReturnValue({
        customizedPage: { entityHeader: { properties: ['tier', 'owners'] } },
      });

      render(<DataAssetsHeader {...mockProps} />);

      expect(headerPropertyIds()).toEqual([
        'header-property-tier',
        'header-property-owners',
      ]);
    });

    it('draws an empty header, not a crash, for a saved header without properties', () => {
      (useCustomPages as jest.Mock).mockReturnValue({
        customizedPage: { entityHeader: {} },
      });

      render(<DataAssetsHeader {...mockProps} />);

      expect(
        screen.getByTestId('data-asset-header-metadata')
      ).toBeInTheDocument();
      expect(
        within(
          screen.getByTestId('data-asset-header-metadata')
        ).queryAllByTestId(/^header-property-/)
      ).toHaveLength(0);
    });

    it('edits the draft header, not the saved one, on the customize page', () => {
      (useCustomPages as jest.Mock).mockReturnValue({
        customizedPage: { entityHeader: { properties: ['tier'] } },
      });

      render(
        <DataAssetsHeader
          {...mockProps}
          isCustomizedView
          entityHeader={{ properties: ['owners'] }}
          onEntityHeaderChange={jest.fn()}
        />
      );

      expect(headerPropertyIds()).toEqual(['header-property-owners']);
      expect(screen.getByTestId('customize-header-button')).toBeInTheDocument();
    });

    describe('for a user who can edit the asset', () => {
      const editPermissions = {
        ...DEFAULT_ENTITY_PERMISSION,
        EditAll: true,
        EditOwners: true,
      };
      const tableProps: DataAssetsHeaderProps = {
        ...mockProps,
        dataAsset: mockProps.dataAsset as unknown as Table,
        entityType: EntityType.TABLE,
        permissions: editPermissions,
        onUpdateRetentionPeriod: jest.fn(),
      };

      beforeEach(() => {
        (useEntityPermissions as jest.Mock).mockReturnValue({
          ...getDerivedPermissionFlags(editPermissions),
          isLoading: false,
          error: null,
          refresh: jest.fn(),
        });
      });

      it.each([
        ['domain-picker', 'add-domain'],
        ['owner-picker', 'edit-owner'],
        ['certification-picker', 'edit-certification'],
      ])(
        'offers Add for an empty value inside %s',
        (pickerTestId, triggerTestId) => {
          render(<DataAssetsHeader {...tableProps} />);

          const trigger = within(screen.getByTestId(pickerTestId)).getByTestId(
            triggerTestId
          );

          expect(trigger).toHaveTextContent('label.add');
        }
      );

      it('opens the retention period editor from Add', () => {
        render(<DataAssetsHeader {...tableProps} />);

        act(() => {
          fireEvent.click(screen.getByTestId('edit-retention-period-button'));
        });

        expect(
          screen.getByTestId('retention-period-modal')
        ).toBeInTheDocument();
      });

      it('shows a set value with the edit trigger beside its label', () => {
        render(
          <DataAssetsHeader
            {...tableProps}
            dataAsset={{
              ...(tableProps.dataAsset as Table),
              retentionPeriod: 'P0Y0M4D',
            }}
          />
        );

        const cell = screen.getByTestId('header-property-retentionPeriod');

        expect(cell).toHaveTextContent('4 days');
        expect(
          within(cell).getByTestId('edit-retention-period-button')
        ).not.toHaveTextContent('label.add');
      });
    });
  });

  it('should render the Tier data if present', () => {
    render(
      <DataAssetsHeader
        {...mockProps}
        dataAsset={{
          ...mockProps.dataAsset,
          tags: [MOCK_TIER_DATA],
        }}
      />
    );

    expect(screen.getByTestId('Tier')).toBeInTheDocument();
  });

  it('should show the Tier description tooltip on the Tier chip', () => {
    render(
      <DataAssetsHeader
        {...mockProps}
        dataAsset={{
          ...mockProps.dataAsset,
          tags: [MOCK_TIER_DATA],
        }}
      />
    );

    act(() => {
      screen.getByTestId('Tier').focus();
    });

    expect(screen.getByRole('tooltip')).toHaveTextContent(
      MOCK_TIER_DATA.tagFQN
    );
  });

  it('shows a dash for an empty tier the user cannot set', () => {
    render(<DataAssetsHeader {...mockProps} />);

    expect(screen.queryByTestId('Tier')).not.toBeInTheDocument();
    expect(screen.getByTestId('header-tier-container')).toHaveTextContent('--');
  });

  it('offers Add in the tier picker for an empty tier the user can set', () => {
    render(
      <DataAssetsHeader
        {...mockProps}
        permissions={{ ...DEFAULT_ENTITY_PERMISSION, EditTier: true }}
      />
    );

    const addTier = screen.getByTestId('edit-tier');

    expect(addTier).toHaveTextContent('label.add');
    expect(addTier.closest('div')?.parentElement).toHaveTextContent(
      'TierCard.component'
    );
  });

  it('should not call getDataQualityLineage, if isDqAlertSupported and alert supported is false', () => {
    act(() => {
      render(<DataAssetsHeader {...mockProps} />);
    });

    expect(getDataQualityLineage).not.toHaveBeenCalled();
  });

  it('should not call getDataQualityLineage, if isDqAlertSupported is false & alert supported is true', () => {
    mockIsAlertSupported = true;
    act(() => {
      render(<DataAssetsHeader {...mockProps} />);
    });

    expect(getDataQualityLineage).not.toHaveBeenCalled();

    mockIsAlertSupported = false;
  });

  it('should not call getDataQualityLineage, if isDqAlertSupported is true & alert supported is false', () => {
    act(() => {
      render(<DataAssetsHeader isDqAlertSupported {...mockProps} />);
    });

    expect(getDataQualityLineage).not.toHaveBeenCalled();
  });

  it('should call getDataQualityLineage, if isDqAlertSupported and alert supported is true', () => {
    mockIsAlertSupported = true;
    act(() => {
      render(<DataAssetsHeader isDqAlertSupported {...mockProps} />);
    });

    expect(getDataQualityLineage).toHaveBeenCalledWith(
      'fullyQualifiedName',
      { upstreamDepth: 1, type: EntityType.CONTAINER },
      undefined,
      undefined,
      undefined
    );

    mockIsAlertSupported = false;
  });

  it('should navigate from the accessible DQ failure alert control', async () => {
    mockIsAlertSupported = true;
    jest.mocked(getEntityDetailsPath).mockReturnValueOnce('/lineage');
    jest.mocked(getDataQualityLineage).mockResolvedValueOnce({
      entity: {
        id: 'current-entity',
        type: EntityType.TABLE,
        columns: [],
        entityType: EntityType.TABLE,
        fullyQualifiedName: 'fullyQualifiedName',
      },
      nodes: [
        {
          id: 'upstream-entity',
          type: EntityType.TABLE,
          columns: [],
          entityType: EntityType.TABLE,
          fullyQualifiedName: 'upstreamFullyQualifiedName',
        },
      ],
    });

    render(
      <MemoryRouter>
        <DataAssetsHeader isDqAlertSupported {...mockProps} />
      </MemoryRouter>
    );

    const alertButton = await screen.findByRole('button', {
      name: 'label.check-upstream-failure',
    });

    expect(within(alertButton).queryByRole('link')).not.toBeInTheDocument();

    fireEvent.click(alertButton);

    expect(mockNavigate).toHaveBeenCalledWith({
      pathname: '/lineage',
      search: 'layers%5B0%5D=DataObservability',
    });

    mockIsAlertSupported = false;
  });

  it('should render source URL button when sourceUrl is present', () => {
    const mockSourceUrl = 'http://test-source.com';

    render(
      <DataAssetsHeader
        {...mockProps}
        dataAsset={{
          ...mockProps.dataAsset,
          sourceUrl: mockSourceUrl,
        }}
      />
    );

    const sourceUrlButton = screen.getByTestId('source-url-button');

    const sourceUrlLink = screen.getByRole('link');

    expect(sourceUrlButton).toBeInTheDocument();
    expect(sourceUrlLink).toHaveAttribute('href', mockSourceUrl);
    expect(sourceUrlLink).toHaveAttribute('target', '_blank');
    expect(screen.getByText('label.view-in-service-type')).toBeInTheDocument();
  });

  it('should not render source URL button when sourceUrl is not http(s)', () => {
    render(
      <DataAssetsHeader
        {...mockProps}
        dataAsset={{
          ...mockProps.dataAsset,
          sourceUrl: 'javascript:alert(1)',
        }}
      />
    );

    expect(screen.queryByTestId('source-url-button')).not.toBeInTheDocument();
  });

  it('should show the source URL tooltip when the link receives focus', async () => {
    render(
      <DataAssetsHeader
        {...mockProps}
        dataAsset={{
          ...mockProps.dataAsset,
          sourceUrl: 'http://test-source.com',
        }}
      />
    );

    const sourceUrlButton = screen.getByTestId('source-url-button');

    act(() => {
      fireEvent.keyDown(document, { key: 'Tab' });
      sourceUrlButton.focus();
    });

    expect(sourceUrlButton).toHaveFocus();
    expect(await screen.findByText('label.source-url')).toBeVisible();
  });

  it('should render entity-specific header actions next to the manage menu', () => {
    render(
      <DataAssetsHeader
        {...mockProps}
        headerActions={<button data-testid="custom-header-action">Add</button>}
      />
    );

    expect(screen.getByTestId('custom-header-action')).toBeInTheDocument();
  });

  it('should not render source URL button when sourceUrl is not present', () => {
    render(<DataAssetsHeader {...mockProps} />);

    expect(screen.queryByTestId('source-url-button')).not.toBeInTheDocument();
  });

  it('should render source URL button from endpointURL for API entities', () => {
    const mockEndpointUrl = 'https://petstore3.swagger.io/#/pet';
    const apiEndpointProps = {
      ...mockProps,
      dataAsset: {
        ...mockProps.dataAsset,
        sourceUrl: undefined,
        endpointURL: mockEndpointUrl,
      },
    } as DataAssetsHeaderProps;

    render(<DataAssetsHeader {...apiEndpointProps} />);

    const sourceUrlButton = screen.getByTestId('source-url-button');

    expect(sourceUrlButton).toBeInTheDocument();
    expect(screen.getByRole('link')).toHaveAttribute('href', mockEndpointUrl);
  });

  it('should render the follow button in the stat bar and trigger onFollowClick', () => {
    const onFollowClick = jest.fn();

    render(<DataAssetsHeader {...mockProps} onFollowClick={onFollowClick} />);

    const followButton = screen.getByTestId('entity-follow-button');

    expect(followButton).toBeInTheDocument();
    expect(followButton).toHaveTextContent('label.follow');

    fireEvent.click(followButton);

    expect(onFollowClick).toHaveBeenCalled();
  });

  it('should render the follow button for a non-database service', () => {
    const onFollowClick = jest.fn();

    render(
      <DataAssetsHeader
        {...mockProps}
        dataAsset={{
          ...mockProps.dataAsset,
          serviceType: DashboardServiceType.Looker,
        }}
        entityType={EntityType.DASHBOARD_SERVICE}
        onFollowClick={onFollowClick}
      />
    );

    fireEvent.click(screen.getByTestId('entity-follow-button'));

    expect(onFollowClick).toHaveBeenCalled();
  });

  it('should disable the up-vote button while the vote request is in flight', async () => {
    let resolveVote: () => void = () => undefined;
    const onUpdateVote = jest.fn(
      () =>
        new Promise<void>((resolve) => {
          resolveVote = resolve;
        })
    );

    render(<DataAssetsHeader {...mockProps} onUpdateVote={onUpdateVote} />);

    // Re-query on every interaction: Tooltip wraps a disabled child in a span,
    // so the button is remounted when it flips to disabled and any element
    // captured beforehand is detached.
    fireEvent.click(screen.getByTestId('up-vote-btn'));

    await waitFor(() =>
      expect(screen.getByTestId('up-vote-btn')).toBeDisabled()
    );

    fireEvent.click(screen.getByTestId('up-vote-btn'));

    expect(onUpdateVote).toHaveBeenCalledTimes(1);

    await act(async () => {
      resolveVote();
    });
  });

  it('should disable the follow button while the follow request is in flight', async () => {
    let resolveFollow: () => void = () => undefined;
    const onFollowClick = jest.fn(
      () =>
        new Promise<void>((resolve) => {
          resolveFollow = resolve;
        })
    );

    render(<DataAssetsHeader {...mockProps} onFollowClick={onFollowClick} />);

    fireEvent.click(screen.getByTestId('entity-follow-button'));

    await waitFor(() =>
      expect(screen.getByTestId('entity-follow-button')).toBeDisabled()
    );

    fireEvent.click(screen.getByTestId('entity-follow-button'));

    expect(onFollowClick).toHaveBeenCalledTimes(1);

    await act(async () => {
      resolveFollow();
    });
  });

  it('should render certification only when serviceCategory is undefined', () => {
    const mockCertification: AssetCertification = {
      tagLabel: {
        tagFQN: 'Certification.Bronze',
        name: 'Bronze',
        displayName: 'Bronze_Medal',
        description: 'Bronze certified Data Asset test',
        style: {
          color: '#C08329',
          iconURL: 'BronzeCertification.svg',
        },
        source: TagSource.Classification,
        labelType: LabelType.Manual,
        state: State.Confirmed,
      },
      appliedDate: 1732814645688,
      expiryDate: 1735406645688,
    };

    // Mock useRequiredParamsMock to return undefined serviceCategory
    const useRequiredParamsMock = useRequiredParams as jest.Mock;
    useRequiredParamsMock.mockReturnValue({
      serviceCategory: undefined,
    });

    // Test with certification when serviceCategory is undefined
    const { unmount } = render(
      <DataAssetsHeader
        {...mockProps}
        dataAsset={{
          ...mockProps.dataAsset,
          certification: mockCertification,
        }}
      />
    );

    expect(screen.getByText('label.certification')).toBeInTheDocument();

    const certificatComponent = screen.getByText(`CertificationTag`);

    expect(certificatComponent).toBeInTheDocument();

    // Clean up the first render before rendering again
    unmount();

    // Test without certification when serviceCategory is undefined
    render(<DataAssetsHeader {...mockProps} />);

    expect(screen.getByTestId('certification-label')).toContainHTML('--');

    // Reset the mock to original value
    useRequiredParamsMock.mockReturnValue({
      serviceCategory: ServiceCategory.DATABASE_SERVICES,
    });
  });

  it('should not render certification when serviceCategory has a value', () => {
    const mockCertification: AssetCertification = {
      tagLabel: {
        tagFQN: 'Certification.Bronze',
        name: 'Bronze',
        displayName: 'Bronze_Medal',
        description: 'Bronze certified Data Asset test',
        style: {
          color: '#C08329',
          iconURL: 'BronzeCertification.svg',
        },
        source: TagSource.Classification,
        labelType: LabelType.Manual,
        state: State.Confirmed,
      },
      appliedDate: 1732814645688,
      expiryDate: 1735406645688,
    };

    // serviceCategory is already set to DATABASE_SERVICES by default mock
    render(
      <DataAssetsHeader
        {...mockProps}
        dataAsset={{
          ...mockProps.dataAsset,
          certification: mockCertification,
        }}
      />
    );

    // Certification should not be rendered when serviceCategory has a value
    expect(screen.queryByText('label.certification')).not.toBeInTheDocument();
    expect(screen.queryByText('CertificationTag')).not.toBeInTheDocument();
    expect(screen.queryByTestId('certification-label')).not.toBeInTheDocument();
  });

  it('should submit null style when icon and color are cleared', async () => {
    const onStyleUpdate = jest.fn().mockResolvedValue(undefined);

    render(
      <DataAssetsHeader
        {...mockProps}
        dataAsset={
          {
            ...mockProps.dataAsset,
            style: {
              color: '#123456',
              iconURL: 'https://example.com/icon.svg',
            },
          } as Container
        }
        entityType={EntityType.CONTAINER}
        onStyleUpdate={onStyleUpdate}
      />
    );

    fireEvent.click(screen.getByTestId('submit-empty-style'));

    await waitFor(() => {
      expect(onStyleUpdate).toHaveBeenCalledWith(null);
    });
  });

  it('should trim and submit style when icon or color is set', async () => {
    const onStyleUpdate = jest.fn().mockResolvedValue(undefined);

    render(<DataAssetsHeader {...mockProps} onStyleUpdate={onStyleUpdate} />);

    fireEvent.click(screen.getByTestId('submit-custom-style'));

    await waitFor(() => {
      expect(onStyleUpdate).toHaveBeenCalledWith({
        color: '#654321',
        iconURL: 'https://example.com/icon.svg',
      });
    });
  });

  it('should not render the auto-pilot button when user has no Trigger permission (view-only policy)', () => {
    render(
      <DataAssetsHeader
        {...mockProps}
        dataAsset={{
          ...mockProps.dataAsset,
          serviceType: DatabaseServiceType.BigQuery,
        }}
        disableRunAgentsButton={false}
        entityType={EntityType.DATABASE_SERVICE}
        permissions={{
          ...DEFAULT_ENTITY_PERMISSION,
          ViewAll: true,
          ViewBasic: true,
          Trigger: false,
        }}
      />
    );

    expect(
      screen.queryByTestId('trigger-auto-pilot-application-button')
    ).not.toBeInTheDocument();
  });

  it('should not render the auto-pilot button when user has deny-all permissions', () => {
    render(
      <DataAssetsHeader
        {...mockProps}
        dataAsset={{
          ...mockProps.dataAsset,
          serviceType: DatabaseServiceType.BigQuery,
        }}
        disableRunAgentsButton={false}
        entityType={EntityType.DATABASE_SERVICE}
        permissions={DEFAULT_ENTITY_PERMISSION}
      />
    );

    expect(
      screen.queryByTestId('trigger-auto-pilot-application-button')
    ).not.toBeInTheDocument();
  });

  it.each([
    {
      serviceTrigger: false,
      appTrigger: true,
      serviceEdit: true,
      visible: false,
    },
    {
      serviceTrigger: true,
      appTrigger: false,
      serviceEdit: false,
      visible: false,
    },
    {
      serviceTrigger: true,
      appTrigger: true,
      serviceEdit: false,
      visible: true,
    },
  ])(
    'shows AutoPilot for serviceTrigger=$serviceTrigger and appTrigger=$appTrigger',
    ({ serviceTrigger, appTrigger, serviceEdit, visible }) => {
      (useEntityPermissions as jest.Mock).mockReturnValue({
        ...getDerivedPermissionFlags({
          ...DEFAULT_ENTITY_PERMISSION,
          Trigger: appTrigger,
        }),
        isLoading: false,
        error: null,
        refresh: jest.fn(),
      });
      render(
        <DataAssetsHeader
          {...mockProps}
          dataAsset={{
            ...mockProps.dataAsset,
            serviceType: DatabaseServiceType.BigQuery,
          }}
          entityType={EntityType.DATABASE_SERVICE}
          permissions={{
            ...DEFAULT_ENTITY_PERMISSION,
            EditAll: serviceEdit,
            Trigger: serviceTrigger,
          }}
        />
      );

      expect(
        Boolean(screen.queryByTestId('trigger-auto-pilot-application-button'))
      ).toBe(visible);
    }
  );

  it('should trigger the AutoPilot application when the button is clicked', () => {
    render(
      <DataAssetsHeader
        {...mockProps}
        dataAsset={{
          ...mockProps.dataAsset,
          serviceType: DatabaseServiceType.BigQuery,
        }}
        disableRunAgentsButton={false}
        entityType={EntityType.DATABASE_SERVICE}
        permissions={{ ...DEFAULT_ENTITY_PERMISSION, Trigger: true }}
      />
    );

    const button = screen.getByTestId('trigger-auto-pilot-application-button');

    expect(button).toBeInTheDocument();

    fireEvent.click(button);

    expect(triggerOnDemandApp).toHaveBeenCalledWith(AUTO_PILOT_APP_NAME, {
      entityLink: 'entityFeedLink',
    });
  });

  it('should disable the button when disableRunAgentsButton is true', () => {
    render(
      <DataAssetsHeader
        {...mockProps}
        disableRunAgentsButton
        dataAsset={{
          ...mockProps.dataAsset,
          serviceType: DatabaseServiceType.BigQuery,
        }}
        entityType={EntityType.DATABASE_SERVICE}
        permissions={{ ...DEFAULT_ENTITY_PERMISSION, Trigger: true }}
      />
    );

    const button = screen.getByTestId('trigger-auto-pilot-application-button');

    expect(button).toBeDisabled();
  });

  it('should enable the button when isAutoPilotWorkflowStatusLoading is false', () => {
    render(
      <DataAssetsHeader
        {...mockProps}
        dataAsset={{
          ...mockProps.dataAsset,
          serviceType: DatabaseServiceType.BigQuery,
        }}
        disableRunAgentsButton={false}
        entityType={EntityType.DATABASE_SERVICE}
        permissions={{ ...DEFAULT_ENTITY_PERMISSION, Trigger: true }}
      />
    );

    const button = screen.getByTestId('trigger-auto-pilot-application-button');

    expect(button).toBeEnabled();
  });

  it('should render the button with disableRunAgentsButtonMessage prop when provided', () => {
    const customMessage = 'Custom disable message';
    render(
      <DataAssetsHeader
        {...mockProps}
        disableRunAgentsButton
        dataAsset={{
          ...mockProps.dataAsset,
          serviceType: DatabaseServiceType.BigQuery,
        }}
        disableRunAgentsButtonMessage={customMessage}
        entityType={EntityType.DATABASE_SERVICE}
        permissions={{ ...DEFAULT_ENTITY_PERMISSION, Trigger: true }}
      />
    );

    const button = screen.getByTestId('trigger-auto-pilot-application-button');

    expect(button).toBeDisabled();
    expect(button).toBeInTheDocument();
  });

  it('should render the button when disableRunAgentsButtonMessage is not provided', () => {
    render(
      <DataAssetsHeader
        {...mockProps}
        dataAsset={{
          ...mockProps.dataAsset,
          serviceType: DatabaseServiceType.BigQuery,
        }}
        disableRunAgentsButton={false}
        entityType={EntityType.DATABASE_SERVICE}
        permissions={{ ...DEFAULT_ENTITY_PERMISSION, Trigger: true }}
      />
    );

    const button = screen.getByTestId('trigger-auto-pilot-application-button');

    expect(button).toBeInTheDocument();
    expect(button).toBeEnabled();
  });

  it('should not render the request data access button by default (OSS)', () => {
    render(<DataAssetsHeader {...mockProps} />);

    expect(
      screen.queryByTestId('request-data-access-button')
    ).not.toBeInTheDocument();
  });

  // Behavior parity with base commit 9cf866cd23: `createPermission={permissions?.EditAll}`
  // is unconditional — never gated by `deleted`. Driven through the AnnouncementsWidgetV3Body
  // banner click rather than ManageButton — that's the reachable path for a *deleted*
  // entity, since ManageButton's own `onAnnouncementClick` menu item is independently gated
  // on `!deleted` inside ManageButton itself and would never surface the drawer for a
  // deleted entity in the first place.
  describe('AnnouncementDrawer.createPermission wiring', () => {
    it('grants createPermission for a soft-deleted entity reached by clicking the announcement banner, when EditAll is granted', async () => {
      (getActiveAnnouncements as jest.Mock).mockResolvedValueOnce({
        data: [{ id: 'announcement-1' }],
      });

      render(
        <DataAssetsHeader
          {...mockProps}
          dataAsset={{ ...mockProps.dataAsset, deleted: true }}
          permissions={{ ...DEFAULT_ENTITY_PERMISSION, EditAll: true }}
        />
      );

      fireEvent.click(await screen.findByTestId('announcements-widget-item'));

      expect(await screen.findByTestId('announcement-drawer')).toHaveAttribute(
        'data-create-permission',
        'true'
      );
    });

    it('grants createPermission when EditAll is granted and the entity is not deleted', async () => {
      (getActiveAnnouncements as jest.Mock).mockResolvedValueOnce({
        data: [{ id: 'announcement-1' }],
      });

      render(
        <DataAssetsHeader
          {...mockProps}
          dataAsset={{ ...mockProps.dataAsset, deleted: false }}
          permissions={{ ...DEFAULT_ENTITY_PERMISSION, EditAll: true }}
        />
      );

      fireEvent.click(await screen.findByTestId('announcements-widget-item'));

      expect(await screen.findByTestId('announcement-drawer')).toHaveAttribute(
        'data-create-permission',
        'true'
      );
    });
  });

  it('reloads the announcement banner when the announcement drawer closes', async () => {
    (getActiveAnnouncements as jest.Mock)
      .mockResolvedValueOnce({ data: [{ id: 'announcement-1' }] })
      .mockResolvedValue({ data: [] });

    render(<DataAssetsHeader {...mockProps} />);

    fireEvent.click(await screen.findByTestId('announcements-widget-item'));
    fireEvent.click(await screen.findByTestId('close-announcement-drawer'));

    await waitFor(() =>
      expect(
        screen.queryByTestId('announcements-widget-item')
      ).not.toBeInTheDocument()
    );
  });

  // Behavior parity with base commit 9cf866cd23: editDisplayNamePermission (ManageButton's
  // rename affordance) was NOT deleted-gated in the pre-refactor code (`permissions?.EditAll
  // || permissions?.EditDisplayName`, unconditional) — same as createPermission/
  // onAnnouncementClick above, all three read raw `permissions?.EditAll` ungated in base. It
  // must stay ungated: the only way back from soft-delete lives behind this same
  // ManageButton, so gating its other affordances on `deleted` would strand the entity
  // (TeamDetailsV1 `ungatedFlags` precedent).
  describe('ManageButton.editDisplayNamePermission wiring', () => {
    it('keeps the rename affordance enabled for a soft-deleted entity when EditAll is granted', () => {
      // DEFAULT_ENTITY_PERMISSION sets EditDisplayName: false explicitly, and the
      // field-priority derivation (kept per the ruling — deny-wins is convention) would let
      // that explicit false win over EditAll. Omit the field key entirely so the
      // prioritized lookup falls through to EditAll, isolating the assertion to the
      // deleted-gating fix under test rather than field-vs-EditAll priority.
      const { EditDisplayName: _omitted, ...permissionsWithoutFieldOverride } =
        DEFAULT_ENTITY_PERMISSION;

      render(
        <DataAssetsHeader
          {...mockProps}
          dataAsset={{ ...mockProps.dataAsset, deleted: true }}
          permissions={
            {
              ...permissionsWithoutFieldOverride,
              EditAll: true,
            } as typeof DEFAULT_ENTITY_PERMISSION
          }
        />
      );

      expect(screen.getByTestId('manage-button')).toHaveAttribute(
        'data-edit-display-name-permission',
        'true'
      );
    });

    it('keeps the rename affordance enabled for a soft-deleted entity when EditDisplayName is explicitly granted', () => {
      render(
        <DataAssetsHeader
          {...mockProps}
          dataAsset={{ ...mockProps.dataAsset, deleted: true }}
          permissions={{
            ...DEFAULT_ENTITY_PERMISSION,
            EditAll: false,
            EditDisplayName: true,
          }}
        />
      );

      expect(screen.getByTestId('manage-button')).toHaveAttribute(
        'data-edit-display-name-permission',
        'true'
      );
    });

    it('denies the rename affordance when EditAll and EditDisplayName are both denied, deleted or not', () => {
      render(
        <DataAssetsHeader
          {...mockProps}
          dataAsset={{ ...mockProps.dataAsset, deleted: false }}
          permissions={{ ...DEFAULT_ENTITY_PERMISSION, EditAll: false }}
        />
      );

      expect(screen.getByTestId('manage-button')).toHaveAttribute(
        'data-edit-display-name-permission',
        'false'
      );
    });
  });

  describe('dataContractLatestResultButton', () => {
    const mockGetDataContractStatusIcon =
      getDataContractStatusIcon as jest.Mock;
    const mockUseCustomPages = useCustomPages as jest.Mock;
    const mockGetEntityDetailsPath = getEntityDetailsPath as jest.Mock;

    it('should render data contract button when contract tab is visible and status is in allowed list', async () => {
      mockUseCustomPages.mockReturnValue({
        customizedPage: {
          tabs: [{ id: EntityTabs.CONTRACT }],
        },
      });

      (useEntityDataContract as jest.Mock).mockReturnValue({
        data: MOCK_DATA_CONTRACT,
      });

      await act(async () => {
        render(<DataAssetsHeader {...mockProps} />);
      });

      const button = screen.getByTestId('data-contract-latest-result-btn');

      expect(button).toHaveTextContent('label.entity-failed');
      // Badge error palette on the button: meets contrast in both themes.
      expect(button).toHaveClass(
        'tw:bg-utility-error-50!',
        'tw:text-utility-error-700!'
      );
    });

    it('should tint the aborted contract badge with the orange badge palette on the button', async () => {
      mockUseCustomPages.mockReturnValue({
        customizedPage: { tabs: [{ id: EntityTabs.CONTRACT }] },
      });

      (useEntityDataContract as jest.Mock).mockReturnValue({
        data: {
          ...MOCK_DATA_CONTRACT,
          latestResult: { status: ContractExecutionStatus.Aborted },
        },
      });

      await act(async () => {
        render(<DataAssetsHeader {...mockProps} />);
      });

      expect(screen.getByTestId('data-contract-latest-result-btn')).toHaveClass(
        'tw:bg-utility-orange-50!',
        'tw:text-utility-orange-700!'
      );
    });

    it('should render data contract button when customizedPage tabs is undefined', async () => {
      mockUseCustomPages.mockReturnValue({
        customizedPage: {
          tabs: undefined,
        },
      });

      (useEntityDataContract as jest.Mock).mockReturnValue({
        data: MOCK_DATA_CONTRACT,
      });

      await act(async () => {
        render(<DataAssetsHeader {...mockProps} />);
      });

      expect(
        screen.getByTestId('data-contract-latest-result-btn')
      ).toBeInTheDocument();
    });

    it('should link to the contract tab', async () => {
      mockUseCustomPages.mockReturnValue({
        customizedPage: {
          tabs: [{ id: EntityTabs.CONTRACT }],
        },
      });

      mockGetEntityDetailsPath.mockReturnValue('/contract-tab');

      const mockDataContract = {
        ...MOCK_DATA_CONTRACT,
        latestResult: {
          status: ContractExecutionStatus.Running,
        },
      };

      (useEntityDataContract as jest.Mock).mockReturnValue({
        data: mockDataContract,
      });

      await act(async () => {
        render(<DataAssetsHeader {...mockProps} />);
      });

      expect(mockGetEntityDetailsPath).toHaveBeenCalledWith(
        EntityType.CONTAINER,
        'fullyQualifiedName',
        EntityTabs.CONTRACT
      );
      expect(
        screen.getByTestId('data-contract-latest-result-btn')
      ).toHaveAttribute('href', '/contract-tab');
    });

    it('should not render data contract button when contract tab is not visible', async () => {
      mockUseCustomPages.mockReturnValue({
        customizedPage: {
          tabs: [{ id: EntityTabs.ACTIVITY_FEED }],
        },
      });

      (useEntityDataContract as jest.Mock).mockReturnValue({
        data: MOCK_DATA_CONTRACT,
      });

      await act(async () => {
        render(<DataAssetsHeader {...mockProps} />);
      });

      expect(
        screen.queryByTestId('data-contract-latest-result-btn')
      ).not.toBeInTheDocument();
    });

    it('should not render data contract button when status is not in allowed list', async () => {
      mockUseCustomPages.mockReturnValue({
        customizedPage: {
          tabs: [{ id: EntityTabs.CONTRACT }],
        },
      });

      const mockDataContract = {
        ...MOCK_DATA_CONTRACT,
        latestResult: {
          status: ContractExecutionStatus.Success,
        },
      };

      (useEntityDataContract as jest.Mock).mockReturnValue({
        data: mockDataContract,
      });

      await act(async () => {
        render(<DataAssetsHeader {...mockProps} />);
      });

      expect(
        screen.queryByTestId('data-contract-latest-result-btn')
      ).not.toBeInTheDocument();
    });

    it('should not render data contract button when dataContract is undefined', async () => {
      mockUseCustomPages.mockReturnValue({
        customizedPage: {
          tabs: [{ id: EntityTabs.CONTRACT }],
        },
      });

      (useEntityDataContract as jest.Mock).mockReturnValue({
        data: undefined,
      });

      await act(async () => {
        render(<DataAssetsHeader {...mockProps} />);
      });

      expect(
        screen.queryByTestId('data-contract-latest-result-btn')
      ).not.toBeInTheDocument();
    });

    it('should not render data contract button when latestResult is undefined', async () => {
      mockUseCustomPages.mockReturnValue({
        customizedPage: {
          tabs: [{ id: EntityTabs.CONTRACT }],
        },
      });

      const mockDataContract = {
        ...MOCK_DATA_CONTRACT,
        latestResult: undefined,
      };

      (useEntityDataContract as jest.Mock).mockReturnValue({
        data: mockDataContract,
      });

      await act(async () => {
        render(<DataAssetsHeader {...mockProps} />);
      });

      expect(
        screen.queryByTestId('data-contract-latest-result-btn')
      ).not.toBeInTheDocument();
    });

    it('should render button with icon when getDataContractStatusIcon returns an icon', async () => {
      mockUseCustomPages.mockReturnValue({
        customizedPage: { tabs: [{ id: EntityTabs.CONTRACT }] },
      });
      const TestIcon = (props: { className?: string }) => (
        <svg {...props} data-testid="contract-status-icon" />
      );
      mockGetDataContractStatusIcon.mockReturnValue(TestIcon);

      (useEntityDataContract as jest.Mock).mockReturnValue({
        data: {
          ...MOCK_DATA_CONTRACT,
          latestResult: { status: ContractExecutionStatus.Failed },
        },
      });

      await act(async () => {
        render(<DataAssetsHeader {...mockProps} />);
      });

      const button = screen.getByTestId('data-contract-latest-result-btn');

      expect(
        within(button).getByTestId('contract-status-icon')
      ).toBeInTheDocument();
    });

    it('should render button without icon when getDataContractStatusIcon returns null', async () => {
      mockUseCustomPages.mockReturnValue({
        customizedPage: { tabs: [{ id: EntityTabs.CONTRACT }] },
      });
      mockGetDataContractStatusIcon.mockReturnValue(null);

      (useEntityDataContract as jest.Mock).mockReturnValue({
        data: {
          ...MOCK_DATA_CONTRACT,
          latestResult: { status: ContractExecutionStatus.Failed },
        },
      });

      await act(async () => {
        render(<DataAssetsHeader {...mockProps} />);
      });

      const button = screen.getByTestId('data-contract-latest-result-btn');

      expect(button.querySelector('.anticon')).not.toBeInTheDocument();
    });
  });
});
