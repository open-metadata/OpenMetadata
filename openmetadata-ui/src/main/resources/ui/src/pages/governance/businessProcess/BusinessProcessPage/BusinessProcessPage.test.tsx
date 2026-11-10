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
import { screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { getBusinessProcessByFqn } from '../../../../rest/businessProcessAPI';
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
jest.mock('../../../../hooks/useApplicationStore', () => ({
  useApplicationStore: () => ({ currentUser: { id: 'u-1' } }),
}));
jest.mock('../../../../rest/businessProcessAPI', () => ({
  getBusinessProcessByFqn: jest.fn(),
}));
jest.mock('../../../../utils/RecentActivityUtils', () => ({
  addToRecentViewed: jest.fn(),
}));
jest.mock(
  '../../../../components/Entity/EntityDetailsPageSkeleton/EntityDetailsPageSkeleton',
  () => ({ __esModule: true, default: () => <div data-testid="skeleton" /> })
);
jest.mock(
  '../../../../components/DataAssets/DataAssetsHeader/DataAssetsHeader.component',
  () => ({ DataAssetsHeader: () => <div data-testid="data-assets-header" /> })
);
jest.mock(
  '../../../../components/governance/businessProcess/BusinessProcessDiagram/BusinessProcessDiagram',
  () => ({
    __esModule: true,
    default: ({ canEdit }: { canEdit: boolean }) => (
      <div data-testid="diagram">{String(canEdit)}</div>
    ),
  })
);
jest.mock('../../../../components/PageLayoutV1/PageLayoutV1', () => ({
  __esModule: true,
  default: ({ children }: { children: React.ReactNode }) => <>{children}</>,
}));

const grant = (permissions: Record<string, boolean>) =>
  mockUsePermissions.mockReturnValue({
    permissions,
    isLoading: false,
    ...getDerivedPermissionFlags(permissions as never, false),
  });

const renderPage = () =>
  renderWithQueryClient(
    <MemoryRouter>
      <BusinessProcessPage />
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

  it('renders the header and the diagram, editable only with EditAll', async () => {
    grant({ ViewBasic: true, EditAll: true });
    (getBusinessProcessByFqn as jest.Mock).mockResolvedValue({
      id: 'pm-1',
      name: 'orders-flow',
      fullyQualifiedName: 'orders-flow',
    });

    renderPage();

    expect(await screen.findByTestId('data-assets-header')).toBeInTheDocument();
    expect(screen.getByTestId('diagram')).toHaveTextContent('true');
    expect(getBusinessProcessByFqn).toHaveBeenCalledWith('orders-flow', {
      fields: 'owners,followers,tags,domains,dataProducts,votes,document',
    });
  });

  it('is read-only without EditAll', async () => {
    grant({ ViewBasic: true });
    (getBusinessProcessByFqn as jest.Mock).mockResolvedValue({
      id: 'pm-1',
      name: 'orders-flow',
    });

    renderPage();

    expect(await screen.findByTestId('diagram')).toHaveTextContent('false');
  });
});
