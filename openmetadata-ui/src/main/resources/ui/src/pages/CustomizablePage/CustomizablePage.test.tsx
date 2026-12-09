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

import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { fireEvent, render, screen } from '@testing-library/react';
import { act } from 'react';
import { useParams } from 'react-router-dom';
import { Page, PageType } from '../../generated/system/ui/page';
import {
  mockDocumentData,
  mockPersonaDetails,
  mockPersonaName,
  mockShowErrorToast,
  mockShowSuccessToast,
} from '../../mocks/CustomizablePage.mock';
import { getDocumentByFQN, updateDocument } from '../../rest/DocStoreAPI';
import { getPersonaByName } from '../../rest/PersonaAPI';
import { CustomizablePage } from './CustomizablePage';

jest.mock('../../components/common/DocumentTitle/DocumentTitle', () =>
  jest.fn().mockImplementation(() => <div>DocumentTitle</div>)
);

jest.mock(
  '../../components/MyData/CustomizableComponents/CustomizeMyData/CustomizeMyData',
  () => {
    return jest.fn().mockImplementation(({ onSaveLayout }) => (
      <div data-testid="customize-my-data">
        CustomizeMyData
        <button onClick={() => onSaveLayout()}>Reset layout</button>
      </div>
    ));
  }
);

jest.mock('../../components/common/Loader/Loader', () => {
  return jest.fn().mockImplementation(() => <div>Loader</div>);
});

jest.mock('../../rest/DocStoreAPI', () => ({
  createDocument: jest
    .fn()
    .mockImplementation(() => Promise.resolve(mockDocumentData)),
  getDocumentByFQN: jest
    .fn()
    .mockImplementation(() => Promise.resolve(mockDocumentData)),
  updateDocument: jest
    .fn()
    .mockImplementation(() => Promise.resolve(mockDocumentData)),
}));

jest.mock('../../rest/PersonaAPI', () => ({
  getPersonaByName: jest
    .fn()
    .mockImplementation(() => Promise.resolve(mockPersonaDetails)),
}));

jest.mock('../../utils/ToastUtils', () => ({
  showErrorToast: mockShowErrorToast,
  showSuccessToast: mockShowSuccessToast,
}));

jest.mock('react-router-dom', () => ({
  useParams: jest.fn().mockImplementation(() => ({
    fqn: mockPersonaName,
    pageFqn: PageType.LandingPage,
  })),
  Link: jest.fn().mockImplementation(() => <div>Link</div>),
  useNavigate: jest.fn(),
}));

const mockReset = jest.fn();
const mockSetDocument = jest.fn();
const mockSetCurrentPageType = jest.fn();
let mockStoreDocument: typeof mockDocumentData | null = mockDocumentData;

jest.mock('./CustomizeStore', () => ({
  useCustomizeStore: jest.fn().mockImplementation(() => ({
    document: mockStoreDocument,
    reset: mockReset,
    setDocument: mockSetDocument,
    getNavigation: jest.fn(),
    currentPage: {} as Page,
    getPage: jest.fn(),
    setCurrentPageType: mockSetCurrentPageType,
  })),
}));

jest.mock(
  '../../components/MyData/CustomizableComponents/CustomiseGlossaryTermDetailPage/CustomiseGlossaryTermDetailPage',
  () => {
    return jest
      .fn()
      .mockImplementation(() => <div>CustomizeGlossaryTermDetailPage</div>);
  }
);

jest.mock('../SettingsNavigationPage/SettingsNavigationPage', () => ({
  SettingsNavigationPage: jest.fn().mockImplementation(({ persona }) => (
    <div data-testid="settings-navigation-page">
      <span data-testid="settings-navigation-persona-name">
        {persona?.displayName ?? persona?.name}
      </span>
    </div>
  )),
}));

let queryClient: QueryClient;

const renderCustomizablePage = () =>
  render(
    <QueryClientProvider client={queryClient}>
      <CustomizablePage />
    </QueryClientProvider>
  );

describe('CustomizablePage component', () => {
  beforeEach(() => {
    queryClient = new QueryClient({
      defaultOptions: {
        queries: {
          retry: false,
        },
      },
    });
    (useParams as jest.Mock).mockReturnValue({
      fqn: mockPersonaName,
      pageFqn: PageType.LandingPage,
    });
    mockStoreDocument = mockDocumentData;
    jest.clearAllMocks();
  });

  afterEach(() => {
    queryClient.clear();
  });

  it('CustomizablePage should show ErrorPlaceholder if the API to fetch the persona details fails', async () => {
    (getPersonaByName as jest.Mock).mockImplementationOnce(() =>
      Promise.reject(new Error('API failure'))
    );

    await act(async () => {
      renderCustomizablePage();
    });

    expect(
      screen.getByTestId(
        /(no-data|permission-error|search-error|create-error|assign-error)-placeholder/
      )
    ).toBeInTheDocument();
    expect(screen.queryByTestId('customize-my-data')).toBeNull();
  });

  it('CustomizablePage should show Loader while the layout is being fetched', async () => {
    renderCustomizablePage();

    expect(await screen.findByText('Loader')).toBeInTheDocument();
    expect(
      screen.queryByTestId(
        /(no-data|permission-error|search-error|create-error|assign-error)-placeholder/
      )
    ).toBeNull();
    expect(screen.queryByTestId('CustomizeMyData')).toBeNull();
  });

  it('CustomizablePage should pass the correct page layout data for the persona', async () => {
    await act(async () => {
      renderCustomizablePage();
    });

    expect(screen.getByText('CustomizeMyData')).toBeInTheDocument();
    expect(
      screen.queryByTestId(
        /(no-data|permission-error|search-error|create-error|assign-error)-placeholder/
      )
    ).toBeNull();
  });

  it('CustomizablePage should pass the default layout data when no layout is present for the persona', async () => {
    (getDocumentByFQN as jest.Mock).mockImplementationOnce(() =>
      Promise.reject({
        response: {
          status: 404,
        },
      })
    );
    await act(async () => {
      renderCustomizablePage();
    });

    expect(screen.queryByText('CustomizeMyData')).toBeInTheDocument();
    expect(
      screen.queryByTestId(
        /(no-data|permission-error|search-error|create-error|assign-error)-placeholder/
      )
    ).toBeNull();
  });

  it('does not persist an undefined page when resetting an unsaved layout', async () => {
    await act(async () => {
      renderCustomizablePage();
    });

    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: 'Reset layout' }));
    });

    expect(updateDocument).not.toHaveBeenCalled();
  });

  it('CustomizablePage should return ErrorPlaceHolder for invalid page FQN', async () => {
    (useParams as jest.Mock).mockImplementation(() => ({
      fqn: mockPersonaName,
      pageFqn: 'invalidName',
    }));

    await act(async () => {
      renderCustomizablePage();
    });

    expect(
      screen.queryByTestId(
        /(no-data|permission-error|search-error|create-error|assign-error)-placeholder/
      )
    ).toBeInTheDocument();
    expect(screen.queryByText('Loader')).toBeNull();
    expect(screen.queryByTestId('customize-my-data')).toBeNull();
  });

  it('CustomizablePage should render SettingsNavigationPage with persona for pageFqn "navigation"', async () => {
    (useParams as jest.Mock).mockImplementation(() => ({
      fqn: mockPersonaName,
      pageFqn: 'navigation',
    }));

    await act(async () => {
      renderCustomizablePage();
    });

    expect(screen.getByTestId('settings-navigation-page')).toBeInTheDocument();

    expect(
      screen.getByTestId('settings-navigation-persona-name')
    ).toHaveTextContent(mockPersonaName);
  });

  it('clears the store and does not render the customizer when the document fetch fails', async () => {
    mockStoreDocument = null;
    (getDocumentByFQN as jest.Mock).mockImplementationOnce(() =>
      Promise.reject({ response: { status: 500 } })
    );

    await act(async () => {
      renderCustomizablePage();
    });

    expect(mockReset).toHaveBeenCalled();
    expect(mockShowErrorToast).toHaveBeenCalled();
    expect(
      screen.getByTestId('something-went-wrong-placeholder')
    ).toBeInTheDocument();
    expect(screen.queryByTestId('customize-my-data')).toBeNull();
    expect(updateDocument).not.toHaveBeenCalled();

    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: 'label.reload' }));
    });

    expect(getDocumentByFQN).toHaveBeenCalledTimes(2);
  });

  it('reloads the store when the persona in the URL changes', async () => {
    const { rerender } = await act(async () => renderCustomizablePage());

    (useParams as jest.Mock).mockReturnValue({
      fqn: 'other-persona',
      pageFqn: PageType.LandingPage,
    });

    await act(async () => {
      rerender(
        <QueryClientProvider client={queryClient}>
          <CustomizablePage />
        </QueryClientProvider>
      );
    });

    expect(mockReset).toHaveBeenCalledTimes(2);
    expect(getPersonaByName).toHaveBeenLastCalledWith('other-persona');
    expect(getDocumentByFQN).toHaveBeenLastCalledWith('persona.other-persona');
  });
});
