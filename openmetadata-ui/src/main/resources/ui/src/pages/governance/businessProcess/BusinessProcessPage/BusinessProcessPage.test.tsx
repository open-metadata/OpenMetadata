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
import { fireEvent, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import {
  getBusinessProcessByFqn,
  restoreBusinessProcess,
} from '../../../../rest/businessProcessAPI';
import { renderWithQueryClient } from '../../../../test/unit/test-utils';
import { getDerivedPermissionFlags } from '../../../../utils/PermissionDerivation';
import BusinessProcessPage from './BusinessProcessPage';

const mockUsePermissions = jest.fn();

jest.mock(
  '../../../../hooks/useEntityPermissions/useEntityPermissions',
  () => ({
    useEntityPermissions: () => mockUsePermissions(),
  })
);
jest.mock('../../../../hooks/useFqn', () => ({
  useFqn: () => ({ fqn: 'orders-flow' }),
}));
jest.mock('../../../../rest/businessProcessAPI', () => ({
  getBusinessProcessByFqn: jest.fn(),
  restoreBusinessProcess: jest.fn(),
}));
jest.mock('../../../../utils/RecentActivityUtils', () => ({
  addToRecentViewed: jest.fn(),
}));
jest.mock(
  '../../../../components/Entity/EntityDetailsPageSkeleton/EntityDetailsPageSkeleton',
  () => ({ __esModule: true, default: () => <div data-testid="skeleton" /> })
);
jest.mock(
  '../../../../components/governance/businessProcess/BusinessProcessDiagram/BusinessProcessDiagram',
  () => ({
    __esModule: true,
    default: ({ flags }: { flags: { canEditAll: boolean } }) => (
      <div data-testid="diagram">{String(flags.canEditAll)}</div>
    ),
  })
);
jest.mock(
  '../../../../components/governance/businessProcess/ProcessView/ProcessView',
  () => ({
    __esModule: true,
    default: ({ canEdit }: { canEdit: boolean }) => (
      <div data-testid="view">{String(canEdit)}</div>
    ),
  })
);
jest.mock('../../../../components/common/DocumentTitle/DocumentTitle', () => ({
  __esModule: true,
  default: () => null,
}));

const grant = (permissions: Record<string, boolean>) =>
  mockUsePermissions.mockReturnValue({
    permissions,
    isLoading: false,
    ...getDerivedPermissionFlags(permissions as never, false),
  });

const renderPage = (path = '/businessProcess/orders-flow') =>
  renderWithQueryClient(
    <MemoryRouter initialEntries={[path]}>
      <Routes>
        <Route element={<BusinessProcessPage />} path="/businessProcess/:fqn" />
        <Route
          element={<BusinessProcessPage />}
          path="/businessProcess/:fqn/:tab"
        />
      </Routes>
    </MemoryRouter>
  );

describe('BusinessProcessPage', () => {
  beforeEach(() => jest.clearAllMocks());

  it('shows the permission placeholder without view access and never fetches', () => {
    grant({});

    renderPage();

    expect(
      screen.getByTestId('permission-error-placeholder')
    ).toBeInTheDocument();
    expect(getBusinessProcessByFqn).not.toHaveBeenCalled();
  });

  it('shows the missing-entity placeholder on 404', async () => {
    grant({ ViewBasic: true });
    (getBusinessProcessByFqn as jest.Mock).mockRejectedValue({
      response: { status: 404 },
    });

    renderPage();

    expect(
      await screen.findByTestId('no-data-placeholder')
    ).toBeInTheDocument();
  });

  it('opens the process page in view mode, offering Edit to an editor', async () => {
    grant({ ViewBasic: true, EditAll: true });
    (getBusinessProcessByFqn as jest.Mock).mockResolvedValue({
      id: 'pm-1',
      name: 'orders-flow',
      fullyQualifiedName: 'orders-flow',
    });

    renderPage();

    expect(await screen.findByTestId('view')).toHaveTextContent('true');
    expect(screen.queryByTestId('diagram')).toBeNull();
    expect(getBusinessProcessByFqn).toHaveBeenCalledWith('orders-flow', {
      fields:
        'owners,followers,tags,domains,dataProducts,votes,document,publicationStatus,draft',
    });
  });

  it('marks a deleted process', async () => {
    grant({ ViewBasic: true, EditAll: true });
    (getBusinessProcessByFqn as jest.Mock).mockResolvedValue({
      id: 'pm-1',
      name: 'orders-flow',
      deleted: true,
    });

    renderPage();

    expect(
      await screen.findByTestId('business-process-deleted')
    ).toBeInTheDocument();
    expect(screen.getByTestId('view')).toHaveTextContent('false');
  });

  it('offers Restore on a deleted process to someone who may edit it, and restores it', async () => {
    grant({ ViewBasic: true, EditAll: true });
    (getBusinessProcessByFqn as jest.Mock).mockResolvedValue({
      id: 'pm-1',
      name: 'orders-flow',
      deleted: true,
    });
    (restoreBusinessProcess as jest.Mock).mockResolvedValue({});

    renderPage();
    fireEvent.click(await screen.findByTestId('business-process-restore'));

    await waitFor(() =>
      expect(restoreBusinessProcess).toHaveBeenCalledWith('pm-1')
    );
  });

  it('offers no Restore to someone who may delete but not edit', async () => {
    grant({ ViewBasic: true, Delete: true });
    (getBusinessProcessByFqn as jest.Mock).mockResolvedValue({
      id: 'pm-1',
      name: 'orders-flow',
      deleted: true,
    });

    renderPage();
    await screen.findByTestId('business-process-deleted');

    expect(screen.queryByTestId('business-process-restore')).toBeNull();
  });

  it('opens the designer on the edit tab for an editor', async () => {
    grant({ ViewBasic: true, EditAll: true });
    (getBusinessProcessByFqn as jest.Mock).mockResolvedValue({
      id: 'pm-1',
      name: 'orders-flow',
    });

    renderPage('/businessProcess/orders-flow/edit');

    expect(await screen.findByTestId('diagram')).toHaveTextContent('true');
    expect(screen.queryByTestId('view')).toBeNull();
  });

  it('sends someone without EditAll from the edit tab to the read-only view', async () => {
    grant({ ViewBasic: true });
    (getBusinessProcessByFqn as jest.Mock).mockResolvedValue({
      id: 'pm-1',
      name: 'orders-flow',
    });

    renderPage('/businessProcess/orders-flow/edit');

    expect(await screen.findByTestId('view')).toHaveTextContent('false');
    expect(screen.queryByTestId('diagram')).toBeNull();
  });
});
