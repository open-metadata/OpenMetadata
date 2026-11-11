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
import { act, fireEvent, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { getEntityPermissionByFqn } from '../../../../rest/permissionAPI';
import { searchQuery } from '../../../../rest/searchAPI';
import { renderWithQueryClient } from '../../../../test/unit/test-utils';
import BusinessProcessListPage from './BusinessProcessListPage';

jest.mock('react-router-dom', () => ({
  ...jest.requireActual('react-router-dom'),
  useNavigate: () => jest.fn(),
}));
jest.mock('../../../../rest/searchAPI', () => ({ searchQuery: jest.fn() }));
jest.mock('../../../../rest/businessProcessAPI', () => ({
  deleteBusinessProcess: jest.fn(),
}));
jest.mock('../../../../rest/permissionAPI', () => ({
  getEntityPermissionByFqn: jest.fn(),
}));
let mockProviderPermissions: Record<string, Record<string, boolean>> = {
  businessProcess: { Create: true, ViewAll: true },
};
jest.mock('../../../../context/PermissionProvider/PermissionProvider', () => ({
  usePermissionProvider: () => ({ permissions: mockProviderPermissions }),
}));
jest.mock('../../../../hooks/useApplicationStore', () => ({
  useApplicationStore: () => ({ currentUser: { id: 'me', name: 'me' } }),
}));
jest.mock('../../../../hooks/paging/useSavedPageSize', () => ({
  useSavedPageSize: () => ({ savedPageSize: 15 }),
}));
jest.mock('../../../../components/PageLayoutV1/PageLayoutV1', () => ({
  __esModule: true,
  default: ({ children }: { children: React.ReactNode }) => (
    <div>{children}</div>
  ),
}));
jest.mock(
  '../../../../components/common/atoms/navigation/usePageHeader',
  () => ({
    usePageHeader: ({ actions }: { actions: React.ReactNode }) => ({
      pageHeader: <div>{actions}</div>,
    }),
  })
);
jest.mock('../../../../components/common/NextPrevious/NextPrevious', () => ({
  __esModule: true,
  default: () => null,
}));
jest.mock(
  '../../../../components/governance/businessProcess/BusinessProcessExchange/BusinessProcessImportDialog',
  () => ({ __esModule: true, default: () => null })
);

const ROW = {
  id: '1',
  name: 'orders',
  displayName: 'Order to Cash',
  fullyQualifiedName: 'orders',
  published: true,
  publicationStatus: 'Published',
  revision: 1,
};

describe('BusinessProcessListPage row menu when permissions resolve late', () => {
  it('offers Delete once the permission answer arrives after the rows rendered', async () => {
    let resolvePermission: ((value: unknown) => void) | undefined;
    (searchQuery as jest.Mock).mockImplementation(async ({ pageSize }) => ({
      hits: {
        total: { value: 1 },
        hits: pageSize === 1 ? [] : [{ _source: ROW }],
      },
    }));
    (getEntityPermissionByFqn as jest.Mock).mockImplementation(
      () =>
        new Promise((resolve) => {
          resolvePermission = resolve;
        })
    );

    renderWithQueryClient(
      <MemoryRouter>
        <BusinessProcessListPage />
      </MemoryRouter>
    );
    await screen.findByTestId('business-process-row-orders');

    await act(async () => {
      resolvePermission?.({
        permissions: [
          { operation: 'Delete', access: 'allow' },
          { operation: 'ViewAll', access: 'allow' },
        ],
      });
    });
    fireEvent.click(screen.getByTestId('business-process-actions-orders'));

    expect(
      await screen.findByTestId('business-process-action-delete')
    ).toBeInTheDocument();
  });

  it('offers Duplicate once the create permission arrives after the rows rendered', async () => {
    mockProviderPermissions = {};
    (searchQuery as jest.Mock).mockImplementation(async ({ pageSize }) => ({
      hits: {
        total: { value: 1 },
        hits: pageSize === 1 ? [] : [{ _source: ROW }],
      },
    }));
    (getEntityPermissionByFqn as jest.Mock).mockResolvedValue({
      permissions: [{ operation: 'ViewAll', access: 'allow' }],
    });
    const page = () => (
      <MemoryRouter>
        <BusinessProcessListPage />
      </MemoryRouter>
    );

    const { rerender } = renderWithQueryClient(page());
    await screen.findByTestId('business-process-row-orders');
    mockProviderPermissions = {
      businessProcess: { Create: true, ViewAll: true },
    };
    rerender(page());
    fireEvent.click(screen.getByTestId('business-process-actions-orders'));

    expect(
      await screen.findByTestId('business-process-action-duplicate')
    ).toBeInTheDocument();
  });
});
