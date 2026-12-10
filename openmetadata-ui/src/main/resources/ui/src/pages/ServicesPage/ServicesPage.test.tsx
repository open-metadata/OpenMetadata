/*
 *  Copyright 2024 Collate.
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
import { act, render, screen } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import ServicesPage from './ServicesPage';

jest.mock(
  '../../components/Settings/Services/Ingestion/IngestionPipelineList/IngestionPipelineList.component',
  () => ({
    IngestionPipelineList: jest
      .fn()
      .mockReturnValue(<>mockIngestionPipelineList</>),
  })
);

jest.mock('../../components/Settings/Services/Services', () => {
  return jest.fn().mockReturnValue(<>mockServices</>);
});

jest.mock('../../components/PageLayoutV1/PageLayoutV1', () => {
  return jest.fn().mockImplementation(({ children }) => <>{children}</>);
});

jest.mock(
  '../../components/common/TitleBreadcrumb/TitleBreadcrumb.component',
  () => {
    return jest.fn().mockReturnValue(<>mockTitleBreadcrumb</>);
  }
);

jest.mock('../../context/PermissionProvider/PermissionProvider', () => ({
  usePermissionProvider: jest.fn().mockReturnValue({ permissions: {} }),
}));

jest.mock('../../hooks/authHooks', () => ({
  useAuth: jest.fn().mockReturnValue({
    isAdminUser: true,
  }),
}));

jest.mock('../../utils/GlobalSettingsUtils', () => ({
  getSettingPageEntityBreadCrumb: jest.fn().mockReturnValue({
    getSettingPageEntityBreadCrumb: jest.fn().mockReturnValue([]),
  }),
}));

describe('ServicesPage', () => {
  it('should render Services tab', async () => {
    await act(async () => {
      render(
        <MemoryRouter initialEntries={['/services/databases']}>
          <Routes>
            <Route element={<ServicesPage />} path="/services/:tab" />
          </Routes>
        </MemoryRouter>
      );
    });

    expect(await screen.findByText('mockServices')).toBeInTheDocument();
  });

  it('should render Pipelines tab', async () => {
    await act(async () => {
      render(
        <MemoryRouter initialEntries={['/services/databases?tab=pipelines']}>
          <Routes>
            <Route element={<ServicesPage />} path="/services/:tab" />
          </Routes>
        </MemoryRouter>
      );
    });

    expect(
      await screen.findByText('mockIngestionPipelineList')
    ).toBeInTheDocument();
  });

  it('should redirect to 404 when tab is an unknown service category', async () => {
    await act(async () => {
      render(
        <MemoryRouter initialEntries={['/services/mcp']}>
          <Routes>
            <Route element={<ServicesPage />} path="/services/:tab" />
            <Route element={<>mockNotFound</>} path="/404" />
          </Routes>
        </MemoryRouter>
      );
    });

    expect(await screen.findByText('mockNotFound')).toBeInTheDocument();
    expect(screen.queryByText('mockServices')).not.toBeInTheDocument();
  });

  it('renders the services list without a resource-level view grant, leaving rows to the list API', async () => {
    await act(async () => {
      render(
        <MemoryRouter initialEntries={['/services/databases']}>
          <Routes>
            <Route element={<ServicesPage />} path="/services/:tab" />
          </Routes>
        </MemoryRouter>
      );
    });

    expect(await screen.findByText('mockServices')).toBeInTheDocument();
    expect(
      screen.queryByTestId('permission-error-placeholder')
    ).not.toBeInTheDocument();
  });
});
