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
import AuthenticatedAppRouter from './AuthenticatedAppRouter';

jest.mock('../../context/PermissionProvider/PermissionProvider', () => ({
  usePermissionProvider: jest.fn(() => ({ permissions: {} })),
}));

jest.mock('../../hooks/authHooks', () => ({
  useAuth: jest.fn(() => ({ isAdminUser: false })),
}));

jest.mock(
  '../Settings/Applications/ApplicationsProvider/ApplicationsProvider',
  () => ({
    useApplicationsProvider: jest.fn(() => ({ plugins: [] })),
  })
);

jest.mock('../../pages/DataQuality/DataQualityPage', () => () => (
  <div>DataQualityPage</div>
));

jest.mock('../../pages/IncidentManager/IncidentManagerPage', () => () => (
  <div>IncidentManagerPage</div>
));

jest.mock(
  '../../pages/IncidentManager/IncidentManagerDetailPage/IncidentManagerDetailPage',
  () => () => <div>IncidentManagerDetailPage</div>
);

jest.mock('../../pages/TestCaseVersionPage/TestCaseVersionPage', () => () => (
  <div>TestCaseVersionPage</div>
));

jest.mock('../../pages/UserPage/UserPage.component', () => () => (
  <div>UserPage</div>
));

const renderAt = (path: string) =>
  render(
    <MemoryRouter initialEntries={[path]}>
      <AuthenticatedAppRouter />
    </MemoryRouter>
  );

describe('AuthenticatedAppRouter', () => {
  it('loads the authenticated route module', () => {
    expect(AuthenticatedAppRouter).toBeDefined();
  });

  it.each([
    ['/data-quality', 'DataQualityPage'],
    ['/data-quality/test-cases', 'DataQualityPage'],
    ['/incident-manager', 'IncidentManagerPage'],
    ['/test-case/svc.db.schema.table.test', 'IncidentManagerDetailPage'],
    ['/test-case/svc.db.schema.table.test/versions/0.2', 'TestCaseVersionPage'],
  ])('renders %s without a resource-level view grant', async (path, page) => {
    renderAt(path);

    expect(await screen.findByText(page)).toBeInTheDocument();
    expect(
      screen.queryByTestId('permission-error-placeholder')
    ).not.toBeInTheDocument();
  });

  it.each([
    '/users/admin',
    '/users/admin/task',
    '/users/admin/activity_feed/tasks',
  ])('keeps the classic user page at %s', async (path) => {
    renderAt(path);

    expect(await screen.findByText('UserPage')).toBeInTheDocument();
  });
});
