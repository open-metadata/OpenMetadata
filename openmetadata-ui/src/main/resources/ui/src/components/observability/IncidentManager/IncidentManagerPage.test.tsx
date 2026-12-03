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

import { render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { usePermissionProvider } from '../../../context/PermissionProvider/PermissionProvider';
import IncidentManagerPage from './IncidentManagerPage';

const mockUsePermissionProvider = usePermissionProvider as jest.Mock;

jest.mock('../../../context/PermissionProvider/PermissionProvider', () => ({
  usePermissionProvider: jest.fn(),
}));

jest.mock('./IncidentGroups/IncidentGroupsView', () =>
  jest
    .fn()
    .mockImplementation(
      ({ canEditIncidents }: { canEditIncidents: boolean }) => (
        <div
          data-can-edit={String(canEditIncidents)}
          data-testid="incident-groups-view"
        />
      )
    )
);

jest.mock('./IncidentManagerPageWidgets', () =>
  jest
    .fn()
    .mockImplementation(
      ({ startTs, endTs }: { startTs?: number; endTs?: number }) => (
        <div
          data-end-ts={String(endTs)}
          data-start-ts={String(startTs)}
          data-testid="incident-widgets"
        />
      )
    )
);

jest.mock('../../Learning/LearningIcon/LearningIcon.component', () => ({
  LearningIcon: jest.fn().mockImplementation(() => null),
}));

jest.mock('../../common/DocumentTitle/DocumentTitle', () =>
  jest.fn().mockImplementation(() => null)
);

const withTestCasePermission = (canView?: boolean, canEditStatus = false) =>
  mockUsePermissionProvider.mockReturnValue({
    permissions: {
      testCase:
        canView === undefined
          ? undefined
          : { ViewAll: canView, ViewBasic: canView, EditStatus: canEditStatus },
    },
  });

const renderPage = (search = '') =>
  render(
    <MemoryRouter initialEntries={[`/incident-manager${search}`]}>
      <IncidentManagerPage />
    </MemoryRouter>
  );

describe('IncidentManagerPage (app mode)', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    withTestCasePermission(true);
  });

  it('should render the widgets above the incident groups', () => {
    renderPage();

    expect(screen.getByTestId('incident-widgets')).toBeInTheDocument();
    expect(screen.getByTestId('incident-groups-view')).toBeInTheDocument();
  });

  it('should give the widgets the date range from the URL', () => {
    renderPage(
      '?startTs=1729468800000&endTs=1729555199999&dateField=updatedAt'
    );

    const widgets = screen.getByTestId('incident-widgets');

    expect(widgets).toHaveAttribute('data-start-ts', '1729468800000');
    expect(widgets).toHaveAttribute('data-end-ts', '1729555199999');
  });

  it('should leave the widgets on their default range without a URL range', () => {
    renderPage();

    const widgets = screen.getByTestId('incident-widgets');

    expect(widgets).toHaveAttribute('data-start-ts', 'undefined');
    expect(widgets).toHaveAttribute('data-end-ts', 'undefined');
  });

  it('should offer the bulk actions only to who may change incident statuses', () => {
    renderPage();

    expect(screen.getByTestId('incident-groups-view')).toHaveAttribute(
      'data-can-edit',
      'false'
    );

    withTestCasePermission(true, true);
    renderPage();

    expect(screen.getAllByTestId('incident-groups-view')[1]).toHaveAttribute(
      'data-can-edit',
      'true'
    );
  });

  it('should show the permission placeholder without view access', () => {
    withTestCasePermission(false);

    renderPage();

    expect(
      screen.getByTestId('permission-error-placeholder')
    ).toBeInTheDocument();
    expect(
      screen.queryByTestId('incident-groups-view')
    ).not.toBeInTheDocument();
  });

  it('should treat a permission that has not loaded as no view access', () => {
    withTestCasePermission(undefined);

    renderPage();

    expect(
      screen.getByTestId(
        /(no-data|permission-error|search-error|create-error|assign-error)-placeholder/
      )
    ).toBeInTheDocument();
  });
});
