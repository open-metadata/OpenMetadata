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

import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import React from 'react';
import { MemoryRouter } from 'react-router-dom';
import { act } from 'react-test-renderer';
import { OperationPermission } from '../../context/PermissionProvider/PermissionProvider.interface';
import { Operation } from '../../generated/entity/policies/policy';
import { useBulkEntityPermissions } from '../../hooks/useEntityPermissions/useBulkEntityPermissions';
import { getListKPIs } from '../../rest/KpiAPI';
import { getDerivedPermissionFlags } from '../../utils/PermissionDerivation';
import KPIList from './KPIList';
import { KPI_DATA } from './mocks/KPIList';

const mockNavigate = jest.fn();
const EDIT_AND_DELETE = {
  [Operation.EditAll]: true,
  [Operation.Delete]: true,
} as OperationPermission;

const mockRowPermissions = (byFqn: Record<string, OperationPermission>) =>
  (useBulkEntityPermissions as jest.Mock).mockImplementation(
    (_resource, fqns: string[]) => ({
      permissionsByFqn: {},
      flagsByFqn: Object.fromEntries(
        fqns.map((fqn) => [
          fqn,
          getDerivedPermissionFlags(
            byFqn[fqn] ?? ({} as OperationPermission),
            false
          ),
        ])
      ),
      isLoading: false,
    })
  );

jest.mock('../../hooks/useEntityPermissions/useBulkEntityPermissions', () => ({
  useBulkEntityPermissions: jest.fn(),
}));
jest.mock('react-router-dom', () => ({
  useNavigate: jest.fn().mockImplementation(() => mockNavigate),
  Link: jest
    .fn()
    .mockImplementation(({ children }: { children: React.ReactNode }) => (
      <span>{children}</span>
    )),
}));

jest.mock('../../components/common/DeleteWidget/DeleteEntityModal', () =>
  jest.fn().mockReturnValue(<div data-testid="delete-modal">Delete Modal</div>)
);

jest.mock(
  '../../components/common/RichTextEditor/RichTextEditorPreviewNew',
  () =>
    jest
      .fn()
      .mockReturnValue(
        <div data-testid="richTextEditorPreviewerNew">
          RichTextEditorPreviewerNew
        </div>
      )
);

jest.mock('../../rest/KpiAPI', () => ({
  getListKPIs: jest.fn().mockImplementation(() =>
    Promise.resolve({
      data: KPI_DATA,
      paging: { after: '', before: '', total: 2 },
    })
  ),
}));

jest.mock('../../components/DataInsight/EmptyGraphPlaceholder', () => ({
  EmptyGraphPlaceholder: jest
    .fn()
    .mockImplementation(() => <div>EmptyGraphPlaceholder</div>),
}));

jest.mock('../../utils/PermissionsUtils', () => ({
  ...jest.requireActual('../../utils/PermissionsUtils'),
  checkPermission: jest.fn(),
}));

jest.mock('../../utils/RouterUtils', () => ({
  getKpiPath: jest.fn(),
}));

jest.mock('../../context/PermissionProvider/PermissionProvider', () => ({
  usePermissionProvider: jest.fn().mockReturnValue({
    viewKPIPermission: true,
  }),
}));

describe('KPI list component', () => {
  beforeEach(() => {
    mockRowPermissions(
      Object.fromEntries(
        KPI_DATA.map((kpi) => [kpi.fullyQualifiedName ?? '', EDIT_AND_DELETE])
      )
    );
  });

  it('asks for the saved page size and shows the pager when the server has more KPIs', async () => {
    (getListKPIs as jest.Mock).mockResolvedValueOnce({
      data: KPI_DATA,
      paging: { after: 'next-page', total: 20 },
    });

    render(<KPIList />, { wrapper: MemoryRouter });

    // The fetched page never holds more rows than the page size, so only the cursor can say a
    // second page exists.
    expect(await screen.findByTestId('next')).toBeInTheDocument();
    expect(getListKPIs).toHaveBeenCalledWith(
      expect.objectContaining({ limit: 15 })
    );
  });

  it('shows the pager when every KPI fits on one page', async () => {
    render(<KPIList />, { wrapper: MemoryRouter });

    expect(await screen.findByText('Description KPI')).toBeInTheDocument();
    expect(screen.getByTestId('next')).toBeInTheDocument();
  });

  it('hides the pager when there are no KPIs', async () => {
    (getListKPIs as jest.Mock).mockResolvedValueOnce({
      data: [],
      paging: { total: 0 },
    });
    render(<KPIList />, { wrapper: MemoryRouter });

    await waitFor(() => expect(getListKPIs).toHaveBeenCalled());

    expect(screen.queryByTestId('next')).not.toBeInTheDocument();
  });

  it('Should render the kpi list', async () => {
    render(<KPIList />, { wrapper: MemoryRouter });

    const container = await screen.findByTestId('kpi-table');
    const descriptionKPI = await screen.findByText('Description KPI');
    const ownerKPI = await screen.findByText('Owner KPI');

    expect(container).toBeInTheDocument();

    expect(descriptionKPI).toBeInTheDocument();
    expect(ownerKPI).toBeInTheDocument();
  });

  it('sizes the KPI columns to their content instead of fixed equal widths', async () => {
    render(<KPIList />, { wrapper: MemoryRouter });

    await screen.findByText('Description KPI');

    expect(screen.getByRole('grid')).not.toHaveClass('tw:table-fixed');
  });

  it('Action button should work', async () => {
    const KPI = KPI_DATA[0];

    render(<KPIList />, { wrapper: MemoryRouter });

    const editButton = await screen.findByTestId(
      `edit-action-${KPI.displayName}`
    );
    const deleteButton = await screen.findByTestId(
      `delete-action-${KPI.displayName}`
    );

    expect(editButton).toBeInTheDocument();
    expect(deleteButton).toBeInTheDocument();

    await act(async () => {
      fireEvent.click(editButton);
    });

    expect(mockNavigate).toHaveBeenCalled();

    await act(async () => {
      fireEvent.click(deleteButton);
    });

    expect(await screen.findByTestId('delete-modal')).toBeInTheDocument();
  });

  it('enables edit and delete per KPI from the user KPI permissions, not admin status', async () => {
    const [editable, readOnly] = KPI_DATA;
    mockRowPermissions({
      [editable.fullyQualifiedName ?? '']: EDIT_AND_DELETE,
    });

    render(<KPIList />, { wrapper: MemoryRouter });

    expect(
      await screen.findByTestId(`edit-action-${editable.displayName}`)
    ).toBeEnabled();
    expect(
      screen.getByTestId(`delete-action-${editable.displayName}`)
    ).toBeEnabled();
    expect(
      screen.getByTestId(`edit-action-${readOnly.displayName}`)
    ).toBeDisabled();
    expect(
      screen.getByTestId(`delete-action-${readOnly.displayName}`)
    ).toBeDisabled();
    expect(useBulkEntityPermissions).toHaveBeenCalledWith('kpi', [
      editable.fullyQualifiedName,
      readOnly.fullyQualifiedName,
    ]);
  });

  it('gates edit and delete separately', async () => {
    const [kpi] = KPI_DATA;
    mockRowPermissions({
      [kpi.fullyQualifiedName ?? '']: {
        [Operation.EditAll]: false,
        [Operation.Delete]: true,
      } as OperationPermission,
    });

    render(<KPIList />, { wrapper: MemoryRouter });

    expect(
      await screen.findByTestId(`edit-action-${kpi.displayName}`)
    ).toBeDisabled();
    expect(
      screen.getByTestId(`delete-action-${kpi.displayName}`)
    ).toBeEnabled();
  });
});
