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
import React from 'react';
import { usePermissionProvider } from '../../context/PermissionProvider/PermissionProvider';
import { OperationPermission } from '../../context/PermissionProvider/PermissionProvider.interface';
import { mockEntityPermissions } from '../../pages/DatabaseSchemaPage/mocks/DatabaseSchemaPage.mock';
import { getIngestionPipelines } from '../../rest/ingestionPipelineAPI';
import {
  addTestCasesToLogicalTestSuiteBulk,
  getListTestCaseBySearch,
  getTestSuiteByName,
  restoreTestSuite,
  updateTestSuiteById,
} from '../../rest/testAPI';
import { renderWithQueryClient } from '../../test/unit/test-utils';
import observabilityRouterClassBase from '../../utils/ObservabilityRouterClassBase';
import { getDerivedPermissionFlags } from '../../utils/PermissionDerivation';
import TestSuiteDetailsPage from './TestSuiteDetailsPage.component';

// The page's hook now reads permissions via useEntityPermissions rather than the raw
// PermissionProvider context, so mocking that hook (instead of the old
// getEntityPermissionByFqn REST boundary) drives the page's permission-gated behavior in
// these tests — same approach as TableDetailsPageV1.test.tsx.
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

jest.mock('../../hooks/useEntityPermissions/useEntityPermissions', () => ({
  useEntityPermissions: (...args: unknown[]) =>
    mockUseEntityPermissions(...args),
}));

jest.mock('@openmetadata/ui-core-components', () => {
  const actual = jest.requireActual('@openmetadata/ui-core-components');

  return {
    ...actual,
    Button: ({
      children,
      onPress,
      onClick,
      iconLeading: _iconLeading,
      ...props
    }: {
      children?: React.ReactNode;
      onPress?: () => void;
      onClick?: () => void;
      iconLeading?: unknown;
      [key: string]: unknown;
    }) => (
      <button type="button" onClick={onPress ?? onClick} {...props}>
        {children}
      </button>
    ),
    DialogTrigger: ({
      children,
      isOpen,
      onOpenChange,
      ...props
    }: {
      children: React.ReactNode;
      isOpen?: boolean;
      onOpenChange?: (open: boolean) => void;
      [key: string]: unknown;
    }) => {
      const childArray = React.Children.toArray(children);
      const trigger = childArray[0];
      const overlay = childArray.slice(1);

      return (
        <div data-testid="dialog-trigger" {...props}>
          {React.isValidElement(trigger) &&
            React.cloneElement(
              trigger as React.ReactElement<{ onPress?: () => void }>,
              {
                onPress: () => onOpenChange?.(true),
              }
            )}
          {isOpen &&
            overlay.map((child) =>
              React.isValidElement(child)
                ? React.cloneElement(
                    child as React.ReactElement<{ isOpen?: boolean }>,
                    { isOpen: true }
                  )
                : child
            )}
        </div>
      );
    },
    Dialog: Object.assign(
      ({
        children,
        className,
        ...props
      }: {
        children: React.ReactNode;
        className?: string;
        [key: string]: unknown;
      }) => (
        <div
          aria-modal="true"
          className={className}
          data-testid="dialog"
          role="dialog"
          {...props}>
          {children}
        </div>
      ),
      {
        Content: ({
          children,
          ...contentProps
        }: {
          children: React.ReactNode;
          [key: string]: unknown;
        }) => (
          <div data-testid="dialog-content" {...contentProps}>
            {children}
          </div>
        ),
      }
    ),
    Modal: ({
      children,
      className,
      ...props
    }: {
      children: React.ReactNode;
      className?: string;
      [key: string]: unknown;
    }) => (
      <div className={className} data-testid="modal" {...props}>
        {children}
      </div>
    ),
    ModalOverlay: ({
      children,
      isOpen,
      onOpenChange: _onOpenChange,
      ...props
    }: {
      children: React.ReactNode;
      isOpen?: boolean;
      onOpenChange?: (open: boolean) => void;
      [key: string]: unknown;
    }) =>
      isOpen ? (
        <div data-testid="modal-overlay" {...props}>
          {children}
        </div>
      ) : null,
    Owner: jest.fn().mockImplementation(
      ({
        selectorContent,
      }: {
        selectorContent?: React.ReactElement<{
          onUpdate?: (owners: unknown[]) => void;
        }>;
      }) => {
        const handleUpdate = selectorContent?.props?.onUpdate;

        return (
          <div data-testid="owner-label">
            OwnerLabel.component
            <button
              data-testid="update-owner-btn"
              onClick={() =>
                handleUpdate?.([{ id: 'new-owner', type: 'user' }])
              }>
              Update Owner
            </button>
          </div>
        );
      }
    ),
  };
});

// Mock data
const mockTestSuite = {
  id: 'test-suite-id',
  name: 'test-suite',
  displayName: 'Test Suite',
  fullyQualifiedName: 'testSuiteFQN',
  description: 'Test suite description',
  owners: [{ id: 'owner-1', type: 'user', name: 'John Doe' }],
  domains: [{ id: 'domain-1', type: 'domain', name: 'Engineering' }],
  tests: [],
  deleted: false,
};

const mockTestCases = [
  {
    id: 'test-case-1',
    name: 'test_case_1',
    displayName: 'Test Case 1',
    testDefinition: { id: 'def-1', name: 'definition-1' },
    testSuite: { id: 'test-suite-id', name: 'test-suite' },
  },
  {
    id: 'test-case-2',
    name: 'test_case_2',
    displayName: 'Test Case 2',
    testDefinition: { id: 'def-2', name: 'definition-2' },
    testSuite: { id: 'test-suite-id', name: 'test-suite' },
  },
];

jest.mock('../../components/PageLayoutV1/PageLayoutV1', () => {
  return jest.fn().mockImplementation(({ children }) => <div>{children}</div>);
});
jest.mock('../../components/common/Loader/Loader', () => {
  return jest.fn().mockImplementation(() => <div>Loader.component</div>);
});
jest.mock(
  '../../components/common/HeaderBreadcrumb/HeaderBreadcrumb.component',
  () => {
    return jest
      .fn()
      .mockImplementation(() => <div>HeaderBreadcrumb.component</div>);
  }
);
jest.mock(
  '../../components/common/EntitySummaryDetails/EntitySummaryDetails',
  () => {
    return jest
      .fn()
      .mockImplementation(() => <div>EntitySummaryDetails.component</div>);
  }
);
const mockManageButton = jest
  .fn()
  .mockImplementation(() => <div>ManageButton.component</div>);
jest.mock(
  '../../components/common/EntityPageInfos/ManageButton/ManageButton',
  () => {
    return jest.fn().mockImplementation((props) => mockManageButton(props));
  }
);
jest.mock('../../components/common/EntityDescription/Description', () => {
  return jest.fn().mockImplementation(({ onDescriptionUpdate }) => (
    <div>
      Description.component
      <button
        data-testid="edit-description-btn"
        onClick={() => onDescriptionUpdate('Updated description')}>
        Edit Description
      </button>
    </div>
  ));
});
const mockDataQualityTab = jest.fn();
jest.mock(
  '../../components/Database/Profiler/DataQualityTab/DataQualityTab',
  () => {
    return jest.fn().mockImplementation((props) => {
      const { onTestUpdate, tableHeader } = props;
      mockDataQualityTab(props);

      return (
        <div>
          DataQualityTab.component
          {tableHeader}
          <button
            data-testid="update-test-btn"
            onClick={() =>
              onTestUpdate?.({ id: 'test-1', name: 'updated-test' })
            }>
            Update Test
          </button>
        </div>
      );
    });
  }
);
jest.mock('../../hooks/useApplicationStore', () => {
  return {
    useApplicationStore: jest
      .fn()
      .mockImplementation(() => ({ isAuthDisabled: true })),
  };
});
const mockLocationPathname = '/mock-path';
const mockNavigate = jest.fn();
jest.mock('react-router-dom', () => {
  return {
    useNavigate: jest.fn(() => mockNavigate),
  };
});

jest.mock('../../hooks/useChangeSummary', () => ({
  useChangeSummary: () => ({
    changeSummary: {},
    refetch: jest.fn(),
  }),
}));

jest.mock('../../hooks/useFqn', () => ({
  useFqn: jest.fn(() => ({ fqn: 'testSuiteFQN' })),
}));

jest.mock('../../hooks/useCustomLocation/useCustomLocation', () => ({
  __esModule: true,
  default: () => ({
    pathname: mockLocationPathname,
  }),
}));

jest.mock('../../rest/testAPI');
jest.mock('../../context/PermissionProvider/PermissionProvider');
jest.mock('../../components/common/DomainLabel/DomainLabel.component', () => {
  return {
    DomainLabel: jest.fn().mockImplementation(({ onUpdate }) => (
      <div>
        DomainLabel.component
        <button
          data-testid="update-domain-btn"
          onClick={() => onUpdate?.({ id: 'new-domain', type: 'domain' })}>
          Update Domain
        </button>
      </div>
    )),
  };
});
jest.mock('../../rest/ingestionPipelineAPI');
jest.mock('../../components/common/TabsLabel/TabsLabel.component', () => {
  return jest.fn().mockImplementation(({ id, name }) => (
    <div className="w-full tabs-label-container" data-testid={id}>
      <div className="d-flex justify-between gap-2">{name}</div>
    </div>
  ));
});

jest.mock('../../hooks/useEntityRules', () => ({
  useEntityRules: jest.fn().mockImplementation(() => ({
    entityRules: {
      canAddMultipleUserOwners: true,
      canAddMultipleTeamOwner: true,
      canAddMultipleDomains: true,
    },
  })),
}));

jest.mock(
  '../../components/DataQuality/AddTestCaseList/AddTestCaseList.component',
  () => ({
    AddTestCaseList: jest.fn(
      (props: {
        onSubmit: (payload: {
          selectAll: boolean;
          includeIds: string[];
          excludeIds: string[];
        }) => void | Promise<void>;
        onCancel?: () => void;
      }) => {
        const { onSubmit, onCancel } = props;

        const MockAddTestCaseListPanel = () => {
          const [filtersApplied, setFiltersApplied] = React.useState(false);

          return (
            <div data-testid="add-test-case-list">
              AddTestCaseList.component
              <button
                data-testid="mock-apply-test-case-filters"
                type="button"
                onClick={() => setFiltersApplied(true)}>
                Mock apply filters
              </button>
              {filtersApplied ? (
                <span data-testid="mock-filters-applied">Filters applied</span>
              ) : null}
              <button
                data-testid="submit-bulk-partial-single-id"
                type="button"
                onClick={() =>
                  onSubmit({
                    selectAll: false,
                    includeIds: ['test-case-1'],
                    excludeIds: [],
                  })
                }>
                Submit IDs mode (single)
              </button>
              <button
                data-testid="submit-bulk-select-all"
                type="button"
                onClick={() =>
                  onSubmit({
                    selectAll: true,
                    includeIds: [],
                    excludeIds: [],
                  })
                }>
                Submit All mode
              </button>
              <button
                data-testid="submit-bulk-select-all-with-excludes"
                type="button"
                onClick={() =>
                  onSubmit({
                    selectAll: true,
                    includeIds: [],
                    excludeIds: ['test-case-1', 'test-case-2'],
                  })
                }>
                Submit All mode with excludes
              </button>
              <button
                data-testid="cancel-test-cases-btn"
                type="button"
                onClick={onCancel}>
                Cancel
              </button>
            </div>
          );
        };

        return <MockAddTestCaseListPanel />;
      }
    ),
  })
);

jest.mock(
  '../../components/DataQuality/TestSuite/TestSuitePipelineTab/TestSuitePipelineTab.component',
  () => ({
    __esModule: true,
    default: jest
      .fn()
      .mockImplementation(() => (
        <div data-testid="test-suite-pipeline-tab">
          TestSuitePipelineTab.component
        </div>
      )),
  })
);

jest.mock(
  '../../components/Entity/EntityExportModalProvider/EntityExportModalProvider.component',
  () => ({
    useEntityExportModalProvider: jest.fn(() => ({
      showModal: jest.fn(),
    })),
  })
);

const mockShowErrorToast = jest.fn();
jest.mock('../../utils/ToastUtils', () => ({
  showErrorToast: (...args: unknown[]) => mockShowErrorToast(...args),
}));

describe('TestSuiteDetailsPage component', () => {
  let mockGetTestSuiteByName: jest.Mock;
  let mockGetListTestCaseBySearch: jest.Mock;
  let mockUpdateTestSuiteById: jest.Mock;
  let mockAddTestCasesToLogicalTestSuiteBulk: jest.Mock;
  let mockGetIngestionPipelines: jest.Mock;

  beforeEach(() => {
    jest.clearAllMocks();

    mockGetTestSuiteByName = getTestSuiteByName as jest.Mock;
    mockGetListTestCaseBySearch = getListTestCaseBySearch as jest.Mock;
    mockUpdateTestSuiteById = updateTestSuiteById as jest.Mock;
    mockAddTestCasesToLogicalTestSuiteBulk =
      addTestCasesToLogicalTestSuiteBulk as jest.Mock;
    mockGetIngestionPipelines = getIngestionPipelines as jest.Mock;

    setMockPermissions(mockEntityPermissions);

    (usePermissionProvider as jest.Mock).mockImplementation(() => ({
      permissions: {},
    }));

    mockGetTestSuiteByName.mockResolvedValue(mockTestSuite);
    mockGetListTestCaseBySearch.mockResolvedValue({
      data: mockTestCases,
      paging: { total: 2 },
    });
    mockGetIngestionPipelines.mockResolvedValue({
      data: [],
      paging: { total: 0 },
    });
    mockUpdateTestSuiteById.mockResolvedValue(mockTestSuite);
    mockAddTestCasesToLogicalTestSuiteBulk.mockResolvedValue({});
    (restoreTestSuite as jest.Mock).mockResolvedValue(mockTestSuite);
    mockManageButton.mockClear();
  });

  describe('Render & Initial State', () => {
    it('component should render without crashing', async () => {
      renderWithQueryClient(<TestSuiteDetailsPage />);

      expect(
        await screen.findByText('HeaderBreadcrumb.component')
      ).toBeInTheDocument();
    });

    it('should render all required UI elements', async () => {
      renderWithQueryClient(<TestSuiteDetailsPage />);

      expect(
        await screen.findByText('HeaderBreadcrumb.component')
      ).toBeInTheDocument();
      expect(
        await screen.findByTestId('entity-header-name')
      ).toBeInTheDocument();
      expect(
        await screen.findByText('DomainLabel.component')
      ).toBeInTheDocument();
      expect(
        await screen.findByText('ManageButton.component')
      ).toBeInTheDocument();
      expect(
        await screen.findByText('Description.component')
      ).toBeInTheDocument();
      expect(
        await screen.findByText('DataQualityTab.component')
      ).toBeInTheDocument();
      expect(
        await screen.findByTestId('add-test-case-btn')
      ).toBeInTheDocument();
    });

    it('should search the suite test cases from the table header', async () => {
      renderWithQueryClient(<TestSuiteDetailsPage />);

      const searchInput = await screen.findByTestId(
        'test-suite-test-case-search'
      );
      mockGetListTestCaseBySearch.mockClear();

      fireEvent.change(searchInput, { target: { value: 'test_case_2' } });

      await waitFor(() => {
        expect(mockGetListTestCaseBySearch).toHaveBeenCalledWith(
          expect.objectContaining({ offset: 0, q: 'test_case_2' }),
          expect.objectContaining({ signal: expect.anything() })
        );
      });
    });

    it('should show loader while loading', async () => {
      setMockPermissions({}, { isLoading: true });

      renderWithQueryClient(<TestSuiteDetailsPage />);

      expect(screen.getByText('Loader.component')).toBeInTheDocument();
    });

    it('should fetch test suite data on mount', async () => {
      await act(async () => {
        renderWithQueryClient(<TestSuiteDetailsPage />);
      });

      await waitFor(() => {
        expect(mockGetTestSuiteByName).toHaveBeenCalledWith(
          'testSuiteFQN',
          {
            fields: ['owners', 'domains', 'tests'],
            include: 'all',
          },
          expect.objectContaining({ signal: expect.anything() })
        );
      });
    });

    it('should fetch permissions on mount', async () => {
      await act(async () => {
        renderWithQueryClient(<TestSuiteDetailsPage />);
      });

      expect(mockUseEntityPermissions).toHaveBeenCalledWith(
        'testSuite',
        'testSuiteFQN'
      );
    });

    describe('observabilityRouterClassBase migration', () => {
      it('DataQualityTab breadcrumbData should include test suite item with url from observabilityRouterClassBase.getTestSuitePath', async () => {
        await act(async () => {
          renderWithQueryClient(<TestSuiteDetailsPage />);
        });

        await waitFor(() => {
          expect(mockDataQualityTab).toHaveBeenCalled();
        });

        const fqn = mockTestSuite.fullyQualifiedName;
        const expectedUrl = observabilityRouterClassBase.getTestSuitePath(fqn);

        const lastCallProps =
          mockDataQualityTab.mock.calls[
            mockDataQualityTab.mock.calls.length - 1
          ][0];

        expect(lastCallProps.breadcrumbData).toEqual(
          expect.arrayContaining([
            expect.objectContaining({
              url: expectedUrl,
            }),
          ])
        );
      });
    });
  });

  describe('Props Validation & Permissions', () => {
    it('should show no permission error if user lacks view permissions', async () => {
      setMockPermissions({
        ...mockEntityPermissions,
        ViewAll: false,
        ViewBasic: false,
      });

      await act(async () => {
        renderWithQueryClient(<TestSuiteDetailsPage />);
      });

      expect(
        await screen.findByTestId(
          /(no-data|permission-error|search-error|create-error|assign-error)-placeholder/
        )
      ).toBeInTheDocument();
    });

    it('should hide add test case button if user lacks edit permissions', async () => {
      setMockPermissions({
        ...mockEntityPermissions,
        EditAll: false,
        EditTests: false,
      });

      await act(async () => {
        renderWithQueryClient(<TestSuiteDetailsPage />);
      });

      await waitFor(() => {
        expect(
          screen.queryByTestId('add-test-case-btn')
        ).not.toBeInTheDocument();
      });
    });

    it('should show add test case button if user has EditAll permission', async () => {
      await act(async () => {
        renderWithQueryClient(<TestSuiteDetailsPage />);
      });

      expect(
        await screen.findByTestId('add-test-case-btn')
      ).toBeInTheDocument();
    });

    it('should show add test case button if user has EditTests permission', async () => {
      setMockPermissions({
        ...mockEntityPermissions,
        EditAll: false,
        EditTests: true,
      });

      await act(async () => {
        renderWithQueryClient(<TestSuiteDetailsPage />);
      });

      expect(
        await screen.findByTestId('add-test-case-btn')
      ).toBeInTheDocument();
    });

    it('hides the add test case button when EditTests is explicitly false, even with EditAll true', async () => {
      // Explicit-deny-wins: an explicit `false` on EditTests must win over a `true` EditAll.
      setMockPermissions({
        ...mockEntityPermissions,
        EditAll: true,
        EditTests: false,
      });

      await act(async () => {
        renderWithQueryClient(<TestSuiteDetailsPage />);
      });

      await waitFor(() => {
        expect(
          screen.queryByTestId('add-test-case-btn')
        ).not.toBeInTheDocument();
      });
    });
  });

  describe('User Interactions - Test Case Management', () => {
    it('should open add test case modal when button is clicked', async () => {
      await act(async () => {
        renderWithQueryClient(<TestSuiteDetailsPage />);
      });

      const addButton = await screen.findByTestId('add-test-case-btn');

      await act(async () => {
        fireEvent.click(addButton);
      });

      expect(screen.getByRole('dialog')).toBeInTheDocument();
      expect(screen.getByTestId('add-test-case-list')).toBeInTheDocument();
    });

    it('should close modal when cancel is clicked', async () => {
      await act(async () => {
        renderWithQueryClient(<TestSuiteDetailsPage />);
      });

      const addButton = await screen.findByTestId('add-test-case-btn');
      await act(async () => {
        fireEvent.click(addButton);
      });

      const cancelButton = screen.getByTestId('cancel-test-cases-btn');
      await act(async () => {
        fireEvent.click(cancelButton);
      });

      await waitFor(() => {
        expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
      });
    });

    it('should refetch test cases after adding new ones', async () => {
      await act(async () => {
        renderWithQueryClient(<TestSuiteDetailsPage />);
      });

      // Clear previous calls
      mockGetListTestCaseBySearch.mockClear();

      const addButton = await screen.findByTestId('add-test-case-btn');
      await act(async () => {
        fireEvent.click(addButton);
      });

      const submitButton = screen.getByTestId('submit-bulk-partial-single-id');
      await act(async () => {
        fireEvent.click(submitButton);
      });

      await waitFor(() => {
        expect(mockGetListTestCaseBySearch).toHaveBeenCalled();
      });
    });
  });

  describe('Add test cases — bulk API (IDS vs All mode)', () => {
    const openAddTestCaseModal = async () => {
      await act(async () => {
        renderWithQueryClient(<TestSuiteDetailsPage />);
      });
      const addButton = await screen.findByTestId('add-test-case-btn');
      await act(async () => {
        fireEvent.click(addButton);
      });
      await screen.findByTestId('add-test-case-list');
    };

    it('after filters, selecting one row calls bulk with IDS mode payload (selectAll false, includeIds)', async () => {
      await openAddTestCaseModal();

      await act(async () => {
        fireEvent.click(screen.getByTestId('mock-apply-test-case-filters'));
      });

      expect(screen.getByTestId('mock-filters-applied')).toBeInTheDocument();

      await act(async () => {
        fireEvent.click(screen.getByTestId('submit-bulk-partial-single-id'));
      });

      await waitFor(() => {
        expect(mockAddTestCasesToLogicalTestSuiteBulk).toHaveBeenCalledWith(
          'test-suite-id',
          {
            selectAll: false,
            includeIds: ['test-case-1'],
            excludeIds: [],
          }
        );
      });
      await waitFor(() => {
        expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
      });
    });

    it('without filters, select all calls bulk with All mode payload (selectAll true, empty excludeIds)', async () => {
      await openAddTestCaseModal();

      await act(async () => {
        fireEvent.click(screen.getByTestId('submit-bulk-select-all'));
      });

      await waitFor(() => {
        expect(mockAddTestCasesToLogicalTestSuiteBulk).toHaveBeenCalledWith(
          'test-suite-id',
          {
            selectAll: true,
            includeIds: [],
            excludeIds: [],
          }
        );
      });
      await waitFor(() => {
        expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
      });
    });

    it('without filters, select all then removing top rows calls bulk with All mode and excludeIds', async () => {
      await openAddTestCaseModal();

      await act(async () => {
        fireEvent.click(
          screen.getByTestId('submit-bulk-select-all-with-excludes')
        );
      });

      await waitFor(() => {
        expect(mockAddTestCasesToLogicalTestSuiteBulk).toHaveBeenCalledWith(
          'test-suite-id',
          {
            selectAll: true,
            includeIds: [],
            excludeIds: ['test-case-1', 'test-case-2'],
          }
        );
      });
      await waitFor(() => {
        expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
      });
    });
  });

  describe('User Interactions - Updates', () => {
    it('should handle owner update', async () => {
      await act(async () => {
        renderWithQueryClient(<TestSuiteDetailsPage />);
      });

      const updateOwnerBtn = await screen.findByTestId('update-owner-btn');
      await act(async () => {
        fireEvent.click(updateOwnerBtn);
      });

      await waitFor(() => {
        expect(mockUpdateTestSuiteById).toHaveBeenCalled();
      });
    });

    it('should handle domain update', async () => {
      await act(async () => {
        renderWithQueryClient(<TestSuiteDetailsPage />);
      });

      const updateDomainBtn = await screen.findByTestId('update-domain-btn');
      await act(async () => {
        fireEvent.click(updateDomainBtn);
      });

      await waitFor(() => {
        expect(mockUpdateTestSuiteById).toHaveBeenCalled();
      });
    });

    it('should handle description update', async () => {
      await act(async () => {
        renderWithQueryClient(<TestSuiteDetailsPage />);
      });

      const editDescriptionBtn = await screen.findByTestId(
        'edit-description-btn'
      );
      await act(async () => {
        fireEvent.click(editDescriptionBtn);
      });

      await waitFor(() => {
        expect(mockUpdateTestSuiteById).toHaveBeenCalled();
      });
    });

    it('should handle test case update', async () => {
      await act(async () => {
        renderWithQueryClient(<TestSuiteDetailsPage />);
      });

      const updateTestBtn = await screen.findByTestId('update-test-btn');
      await act(async () => {
        fireEvent.click(updateTestBtn);
      });

      // Test case should be updated in state
      await waitFor(() => {
        expect(screen.getByTestId('update-test-btn')).toBeInTheDocument();
      });
    });
  });

  describe('Async Behavior & API Integration', () => {
    it('should handle test case pagination', async () => {
      mockGetListTestCaseBySearch.mockResolvedValue({
        data: mockTestCases,
        paging: { total: 10 },
      });

      await act(async () => {
        renderWithQueryClient(<TestSuiteDetailsPage />);
      });

      await screen.findByTestId('test-cases');

      expect(mockGetListTestCaseBySearch).toHaveBeenCalledWith(
        expect.objectContaining({
          fields: [
            'testCaseResult',
            'testDefinition',
            'testSuite',
            'incidentId',
            'incidentStatus',
          ],
          testSuiteId: 'test-suite-id',
        }),
        expect.objectContaining({ signal: expect.anything() })
      );
    });

    it('should fetch ingestion pipeline count', async () => {
      mockGetIngestionPipelines.mockResolvedValue({
        data: [],
        paging: { total: 5 },
      });

      renderWithQueryClient(<TestSuiteDetailsPage />);

      await waitFor(() =>
        expect(mockGetIngestionPipelines).toHaveBeenCalledWith(
          expect.objectContaining({
            testSuite: 'testSuiteFQN',
            pipelineType: ['TestSuite'],
            arrQueryFields: [],
            limit: 0,
          })
        )
      );
    });

    it('should handle test suite fetch success', async () => {
      const customTestSuite = {
        ...mockTestSuite,
        displayName: 'Custom Test Suite',
      };
      mockGetTestSuiteByName.mockResolvedValue(customTestSuite);

      await act(async () => {
        renderWithQueryClient(<TestSuiteDetailsPage />);
      });

      await waitFor(() => {
        expect(
          screen.getByTestId('entity-header-display-name')
        ).toHaveTextContent('Custom Test Suite');
      });
    });
  });

  describe('Negative & Failure Scenarios', () => {
    it('should handle test suite fetch error', async () => {
      const error = new Error('Failed to fetch test suite');
      mockGetTestSuiteByName.mockRejectedValue(error);

      await act(async () => {
        renderWithQueryClient(<TestSuiteDetailsPage />);
      });

      await waitFor(() => {
        expect(mockShowErrorToast).toHaveBeenCalled();
      });
    });

    it('should handle test cases fetch error', async () => {
      mockGetListTestCaseBySearch.mockRejectedValue(
        new Error('Failed to fetch test cases')
      );

      await act(async () => {
        renderWithQueryClient(<TestSuiteDetailsPage />);
      });

      await waitFor(() => {
        expect(mockShowErrorToast).toHaveBeenCalled();
      });
    });

    it('should handle permission fetch error', async () => {
      const error = new Error('Permission fetch failed');
      setMockPermissions({}, { error });

      await act(async () => {
        renderWithQueryClient(<TestSuiteDetailsPage />);
      });

      await waitFor(() => {
        expect(mockShowErrorToast).toHaveBeenCalledWith(error);
      });
    });

    it('should handle add test case error', async () => {
      const error = new Error('Failed to add test cases');
      mockAddTestCasesToLogicalTestSuiteBulk.mockRejectedValue(error);

      await act(async () => {
        renderWithQueryClient(<TestSuiteDetailsPage />);
      });

      const addButton = await screen.findByTestId('add-test-case-btn');
      await act(async () => {
        fireEvent.click(addButton);
      });

      const submitButton = screen.getByTestId('submit-bulk-partial-single-id');
      await act(async () => {
        fireEvent.click(submitButton);
      });

      await waitFor(() => {
        expect(mockShowErrorToast).toHaveBeenCalledWith(error);
      });
    });

    it('should handle update test suite error', async () => {
      const error = new Error('Update failed');
      mockUpdateTestSuiteById.mockRejectedValue(error);

      await act(async () => {
        renderWithQueryClient(<TestSuiteDetailsPage />);
      });

      const updateOwnerBtn = await screen.findByTestId('update-owner-btn');
      await act(async () => {
        fireEvent.click(updateOwnerBtn);
      });

      await waitFor(() => {
        expect(mockShowErrorToast).toHaveBeenCalledWith(error);
      });
    });

    it('should handle empty test suite data gracefully', async () => {
      mockGetTestSuiteByName.mockResolvedValue(undefined);

      await act(async () => {
        renderWithQueryClient(<TestSuiteDetailsPage />);
      });

      // When the suite fetch resolves to no data, the page should fall back to
      // the error placeholder rather than rendering a degraded empty header.
      expect(
        await screen.findByTestId(
          /(no-data|permission-error|search-error|create-error|assign-error)-placeholder/
        )
      ).toBeInTheDocument();
    });

    it('should handle empty test cases list', async () => {
      mockGetListTestCaseBySearch.mockResolvedValue({
        data: [],
        paging: { total: 0 },
      });

      await act(async () => {
        renderWithQueryClient(<TestSuiteDetailsPage />);
      });

      await waitFor(() => {
        expect(
          screen.getByText('DataQualityTab.component')
        ).toBeInTheDocument();
      });
    });
  });

  describe('Tabs & Navigation', () => {
    it('should render test cases tab by default', async () => {
      await act(async () => {
        renderWithQueryClient(<TestSuiteDetailsPage />);
      });

      expect(await screen.findByTestId('test-cases')).toBeInTheDocument();
    });

    it('should render pipeline tab', async () => {
      await act(async () => {
        renderWithQueryClient(<TestSuiteDetailsPage />);
      });

      expect(await screen.findByTestId('pipeline')).toBeInTheDocument();
    });

    it('should tell the pipeline tab a deleted suite is deleted', async () => {
      const TestSuitePipelineTab = jest.requireMock(
        '../../components/DataQuality/TestSuite/TestSuitePipelineTab/TestSuitePipelineTab.component'
      ).default;
      mockGetTestSuiteByName.mockResolvedValue({
        ...mockTestSuite,
        deleted: true,
      });

      await act(async () => {
        renderWithQueryClient(<TestSuiteDetailsPage />);
      });

      const pipelineTab = await screen.findByTestId('pipeline');

      await act(async () => {
        fireEvent.click(pipelineTab);
      });

      expect(
        await screen.findByTestId('test-suite-pipeline-tab')
      ).toBeInTheDocument();
      expect(TestSuitePipelineTab).toHaveBeenLastCalledWith(
        expect.objectContaining({ deleted: true }),
        expect.anything()
      );
    });

    it('should navigate after delete action', async () => {
      await act(async () => {
        renderWithQueryClient(<TestSuiteDetailsPage />);
      });

      // The afterDeleteAction is passed to ManageButton
      // We can't directly test it without triggering the delete,
      // but we can verify the component renders
      expect(
        await screen.findByText('ManageButton.component')
      ).toBeInTheDocument();
    });
  });

  describe('Edge Cases', () => {
    it('should handle test suite with no owners', async () => {
      mockGetTestSuiteByName.mockResolvedValue({
        ...mockTestSuite,
        owners: undefined,
      });

      await act(async () => {
        renderWithQueryClient(<TestSuiteDetailsPage />);
      });

      expect(await screen.findByTestId('owner-label')).toBeInTheDocument();
    });

    it('should handle test suite with no domains', async () => {
      mockGetTestSuiteByName.mockResolvedValue({
        ...mockTestSuite,
        domains: undefined,
      });

      await act(async () => {
        renderWithQueryClient(<TestSuiteDetailsPage />);
      });

      expect(
        await screen.findByText('DomainLabel.component')
      ).toBeInTheDocument();
    });

    it('should handle test suite with no description', async () => {
      mockGetTestSuiteByName.mockResolvedValue({
        ...mockTestSuite,
        description: '',
      });

      await act(async () => {
        renderWithQueryClient(<TestSuiteDetailsPage />);
      });

      expect(
        await screen.findByText('Description.component')
      ).toBeInTheDocument();
    });

    it('should handle deleted test suite', async () => {
      mockGetTestSuiteByName.mockResolvedValue({
        ...mockTestSuite,
        deleted: true,
      });

      await act(async () => {
        renderWithQueryClient(<TestSuiteDetailsPage />);
      });

      expect(
        await screen.findByText('ManageButton.component')
      ).toBeInTheDocument();
    });

    it('should handle test cases with no IDs', async () => {
      await act(async () => {
        renderWithQueryClient(<TestSuiteDetailsPage />);
      });

      const addButton = await screen.findByTestId('add-test-case-btn');
      await act(async () => {
        fireEvent.click(addButton);
      });

      await screen.findByTestId('add-test-case-list');

      const AddTestCaseList =
        require('../../components/DataQuality/AddTestCaseList/AddTestCaseList.component')
          .AddTestCaseList as jest.Mock;
      const lastCall =
        AddTestCaseList.mock.calls[AddTestCaseList.mock.calls.length - 1];
      const onSubmit = lastCall?.[0]?.onSubmit;

      expect(onSubmit).toBeDefined();

      await act(async () => {
        onSubmit({
          selectAll: false,
          includeIds: [],
          excludeIds: [],
        });
      });

      await waitFor(() => {
        expect(mockAddTestCasesToLogicalTestSuiteBulk).toHaveBeenCalledWith(
          'test-suite-id',
          {
            selectAll: false,
            includeIds: [],
            excludeIds: [],
          }
        );
      });
    });
  });

  describe('ManageButton restore wiring', () => {
    it('should not force hard-delete-only and should wire restore props for an active test suite', async () => {
      await act(async () => {
        renderWithQueryClient(<TestSuiteDetailsPage />);
      });

      await waitFor(() => {
        expect(mockManageButton).toHaveBeenCalled();
      });

      expect(mockManageButton).toHaveBeenCalledWith(
        expect.objectContaining({
          canDelete: true,
          canRestore: true,
          deleted: false,
          entityType: 'testSuite',
          onRestoreEntity: expect.any(Function),
        })
      );

      const props = mockManageButton.mock.calls[0][0];

      expect(props.allowSoftDelete).not.toBe(false);
    });

    it('should wire restore for a soft-deleted test suite', async () => {
      mockGetTestSuiteByName.mockResolvedValue({
        ...mockTestSuite,
        deleted: true,
      });

      await act(async () => {
        renderWithQueryClient(<TestSuiteDetailsPage />);
      });

      await waitFor(() => {
        expect(mockManageButton).toHaveBeenCalled();
      });

      expect(mockManageButton).toHaveBeenCalledWith(
        expect.objectContaining({
          canDelete: true,
          canRestore: true,
          deleted: true,
          onRestoreEntity: expect.any(Function),
        })
      );

      const props = mockManageButton.mock.calls[0][0];

      // A deleted suite must not offer soft-delete again (it is already
      // soft-deleted); the modal should allow hard-delete only.
      expect(props.allowSoftDelete).toBe(false);
    });

    it('should deny restore when EditAll is not granted', async () => {
      setMockPermissions({
        ...mockEntityPermissions,
        EditAll: false,
      });

      await act(async () => {
        renderWithQueryClient(<TestSuiteDetailsPage />);
      });

      await waitFor(() => {
        expect(mockManageButton).toHaveBeenCalled();
      });

      expect(mockManageButton).toHaveBeenCalledWith(
        expect.objectContaining({
          canRestore: false,
          onRestoreEntity: expect.any(Function),
        })
      );
    });

    it('should call restoreTestSuite when onRestoreEntity is invoked', async () => {
      await act(async () => {
        renderWithQueryClient(<TestSuiteDetailsPage />);
      });

      await waitFor(() => {
        expect(mockManageButton).toHaveBeenCalled();
      });

      const props = mockManageButton.mock.calls[0][0];

      await act(async () => {
        await props.onRestoreEntity();
      });

      expect(restoreTestSuite).toHaveBeenCalledWith(mockTestSuite.id);
    });
  });
});
