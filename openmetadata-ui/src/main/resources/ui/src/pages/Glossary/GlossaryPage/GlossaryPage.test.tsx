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
import ResizableLeftPanels from '../../../components/common/ResizablePanels/ResizableLeftPanels';
import * as useGlossaryStoreModule from '../../../components/Glossary/useGlossary.store';
import { usePermissionProvider } from '../../../context/PermissionProvider/PermissionProvider';
import { Glossary } from '../../../generated/entity/data/glossary';
import { useFqn } from '../../../hooks/useFqn';
import { MOCK_GLOSSARY } from '../../../mocks/Glossary.mock';
import {
  getGlossariesByName,
  getGlossariesList,
  getGlossaryTermByFQN,
  patchGlossaryTerm,
} from '../../../rest/glossaryAPI';
import { renderWithQueryClient } from '../../../test/unit/test-utils';
import GlossaryPage from './GlossaryPage.component';

const mockNavigate = jest.fn();
const mockLocationPathname = '/mock-path';

jest.mock('../../../hooks/useFqn', () => ({
  useFqn: jest.fn().mockReturnValue({ fqn: 'Business glossary' }),
}));

jest.mock('react-router-dom', () => ({
  useParams: jest.fn().mockReturnValue({
    glossaryName: 'GlossaryName',
  }),
  useLocation: jest.fn().mockImplementation(() => ({
    pathname: mockLocationPathname,
  })),
  useNavigate: jest.fn().mockImplementation(() => mockNavigate),
}));

const mockHandlePagingChange = jest.fn();

jest.mock('../../../hooks/paging/usePaging', () => ({
  usePaging: jest.fn(() => ({
    paging: {},
    pageSize: 15,
    handlePagingChange: mockHandlePagingChange,
  })),
}));

jest.mock('../../../hooks/useElementInView', () => ({
  useElementInView: jest.fn(() => [jest.fn(), false]),
}));

jest.mock('../../../utils/useRequiredParams', () => ({
  useRequiredParams: jest.fn(() => ({ action: '' })),
}));

jest.mock('../../../components/MyData/LeftSidebar/LeftSidebar.component', () =>
  jest.fn().mockReturnValue(<p>Sidebar</p>)
);

const mockGetEntityPermissionByFqn = jest.fn().mockResolvedValue({});

jest.mock('../../../context/PermissionProvider/PermissionProvider', () => {
  return {
    usePermissionProvider: jest.fn(() => ({
      getEntityPermissionByFqn: mockGetEntityPermissionByFqn,
      permissions: {
        glossary: { ViewAll: true, ViewBasic: true },
        glossaryTerm: { ViewAll: true, ViewBasic: true },
      },
    })),
  };
});

jest.mock('../../../hoc/withPageLayout', () => ({
  withPageLayout: jest.fn().mockImplementation((Component) => {
    const WrappedComponent = (props: Record<string, unknown>) => (
      <Component {...props} />
    );

    return WrappedComponent;
  }),
}));

jest.mock('../../../context/AsyncDeleteProvider/AsyncDeleteProvider', () => ({
  useAsyncDeleteProvider: jest.fn(() => ({
    handleOnAsyncEntityDeleteConfirm: jest.fn().mockResolvedValue(undefined),
  })),
  useOnAsyncDeleteCompleted: jest.fn(),
}));

const mockSetGlossaries = jest.fn();
const mockSetActiveGlossary = jest.fn();
const mockUpdateActiveGlossary = jest.fn();
const mockUpdateGlossaryInList = jest.fn();

jest.mock('../../../components/Glossary/useGlossary.store', () => ({
  useGlossaryStore: jest.fn(() => ({
    glossaries: [MOCK_GLOSSARY],
    setGlossaries: mockSetGlossaries,
    activeGlossary: MOCK_GLOSSARY,
    setActiveGlossary: mockSetActiveGlossary,
    updateActiveGlossary: mockUpdateActiveGlossary,
    updateGlossary: mockUpdateGlossaryInList,
  })),
}));

jest.mock('../../../components/Glossary/GlossaryV1.component', () => {
  return jest.fn().mockImplementation((props) => (
    <div>
      <p> Glossary.component</p>
      <button
        data-testid="handleGlossaryTermUpdate"
        onClick={() => props.onGlossaryTermUpdate(MOCK_GLOSSARY)}>
        handleGlossaryTermUpdate
      </button>
      <button
        data-testid="handleGlossaryDelete"
        onClick={() => props.onGlossaryDelete(MOCK_GLOSSARY.id)}>
        handleGlossaryDelete
      </button>
      <button
        data-testid="handleGlossaryTermDelete"
        onClick={() => props.onGlossaryTermDelete(MOCK_GLOSSARY.id)}>
        handleGlossaryTermDelete
      </button>
      <button
        data-testid="updateGlossary"
        onClick={() => props.updateGlossary(MOCK_GLOSSARY)}>
        updateGlossary
      </button>
    </div>
  ));
});

jest.mock(
  '../../../components/Suggestions/SuggestionsProvider/SuggestionsProvider',
  () => jest.fn(({ children }) => children)
);

jest.mock('../GlossaryLeftPanel/GlossaryLeftPanel.component', () => {
  return jest
    .fn()
    .mockImplementation(() => (
      <div data-testid="glossary-left-panel-container">Left Panel</div>
    ));
});

jest.mock('../../../rest/glossaryAPI', () => ({
  deleteGlossary: jest.fn().mockImplementation(() => Promise.resolve()),
  deleteGlossaryTerm: jest.fn().mockImplementation(() => Promise.resolve()),
  getGlossaryTermByFQN: jest
    .fn()
    .mockImplementation(() => Promise.resolve({ data: MOCK_GLOSSARY })),
  getGlossariesList: jest.fn().mockImplementation(() =>
    Promise.resolve({
      data: [MOCK_GLOSSARY],
      paging: { total: 1 },
    })
  ),
  getGlossariesByName: jest
    .fn()
    .mockImplementation(() => Promise.resolve(MOCK_GLOSSARY)),
  patchGlossaryTerm: jest
    .fn()
    .mockImplementation(() => Promise.resolve({ data: MOCK_GLOSSARY })),
  patchGlossaries: jest
    .fn()
    .mockImplementation(() => Promise.resolve({ data: MOCK_GLOSSARY })),
}));

jest.mock(
  '../../../components/common/ResizablePanels/ResizableLeftPanels',
  () =>
    jest.fn().mockImplementation(({ firstPanel, secondPanel }) => (
      <div>
        {firstPanel.children}
        {secondPanel.children}
      </div>
    ))
);

jest.mock('../../../components/common/ResizablePanels/ResizablePanels', () =>
  jest.fn().mockImplementation(({ firstPanel, secondPanel }) => (
    <div>
      {firstPanel.children}
      {secondPanel.children}
    </div>
  ))
);

const mockProps = {
  pageTitle: 'glossary',
};

describe('Glossary list paging', () => {
  const pageOneGlossary = {
    ...MOCK_GLOSSARY,
    id: 'page-one-glossary-id',
    name: 'Page One Glossary',
    fullyQualifiedName: 'Page One Glossary',
  };
  const pageTwoGlossary = {
    ...MOCK_GLOSSARY,
    id: 'page-two-glossary-id',
    name: 'Business Glossary',
    fullyQualifiedName: 'Business Glossary',
  };

  beforeEach(() => {
    jest.clearAllMocks();
    (getGlossariesByName as jest.Mock).mockResolvedValue(MOCK_GLOSSARY);
    (getGlossariesList as jest.Mock).mockResolvedValue({
      data: [MOCK_GLOSSARY],
      paging: { total: 1 },
    });
  });

  it('should publish paging once the whole list has settled', async () => {
    (getGlossariesList as jest.Mock)
      .mockResolvedValueOnce({
        data: [pageOneGlossary],
        paging: { after: 'page-two-cursor', total: 2 },
      })
      .mockResolvedValueOnce({
        data: [pageTwoGlossary],
        paging: { total: 2 },
      });

    renderWithQueryClient(<GlossaryPage {...mockProps} />);

    await screen.findByText(/Glossary.component/i);

    expect(getGlossariesList).toHaveBeenCalledTimes(2);
    expect(mockHandlePagingChange).toHaveBeenCalledTimes(1);
    expect(mockHandlePagingChange).toHaveBeenCalledWith({ total: 2 });

    const settledList = mockSetGlossaries.mock.calls.at(-1)?.[0];

    expect(settledList).toHaveLength(2);
    expect(
      new Set(settledList.map((item: Glossary) => item.fullyQualifiedName)).size
    ).toBe(2);
  });

  it('should refresh only the owning glossary after a term delete', async () => {
    renderWithQueryClient(<GlossaryPage {...mockProps} />);

    await screen.findByText(/Glossary.component/i);

    const listCallsAfterMount = (getGlossariesList as jest.Mock).mock.calls
      .length;

    await act(async () => {
      fireEvent.click(await screen.findByTestId('handleGlossaryTermDelete'));
    });

    expect(getGlossariesByName).toHaveBeenCalledWith(
      'Business glossary',
      expect.anything()
    );
    expect(mockUpdateGlossaryInList).toHaveBeenCalledWith(MOCK_GLOSSARY);
    expect(getGlossariesList).toHaveBeenCalledTimes(listCallsAfterMount);
  });
});

describe('Test GlossaryComponent page', () => {
  it('GlossaryComponent Page Should render', async () => {
    renderWithQueryClient(<GlossaryPage {...mockProps} />);

    const glossaryComponent = await screen.findByText(/Glossary.component/i);

    expect(glossaryComponent).toBeInTheDocument();
  });

  it('All Function call should work properly - part 1', async () => {
    renderWithQueryClient(<GlossaryPage {...mockProps} />);

    const glossaryComponent = await screen.findByText(/Glossary.component/i);

    const updateGlossary = await screen.findByTestId('updateGlossary');

    expect(glossaryComponent).toBeInTheDocument();

    fireEvent.click(updateGlossary);
  });

  it('All Function call should work properly - part 2', async () => {
    renderWithQueryClient(<GlossaryPage {...mockProps} />);

    const glossaryComponent = await screen.findByText(/Glossary.component/i);

    const handleGlossaryTermUpdate = await screen.findByTestId(
      'handleGlossaryTermUpdate'
    );
    const handleGlossaryTermDelete = await screen.findByTestId(
      'handleGlossaryTermDelete'
    );

    expect(glossaryComponent).toBeInTheDocument();

    fireEvent.click(handleGlossaryTermUpdate);
    fireEvent.click(handleGlossaryTermDelete);
  });

  describe('Render Sad Paths', () => {
    it('show error if patchGlossaryTerm API resolves without data', async () => {
      (patchGlossaryTerm as jest.Mock).mockImplementation(() =>
        Promise.resolve({ data: '' })
      );
      renderWithQueryClient(<GlossaryPage {...mockProps} />);
      const handleGlossaryTermUpdate = await screen.findByTestId(
        'handleGlossaryTermUpdate'
      );

      expect(handleGlossaryTermUpdate).toBeInTheDocument();

      await act(async () => {
        fireEvent.click(handleGlossaryTermUpdate);
      });
    });
  });

  describe('handleGlossaryDelete', () => {
    it('should update glossaries list and navigate to first remaining glossary after deletion', async () => {
      const secondGlossary = {
        ...MOCK_GLOSSARY,
        id: 'second-glossary-id',
        name: 'Second Glossary',
        fullyQualifiedName: 'Second Glossary',
      };
      (
        useGlossaryStoreModule.useGlossaryStore as unknown as jest.Mock
      ).mockImplementation(() => ({
        glossaries: [MOCK_GLOSSARY, secondGlossary],
        setGlossaries: mockSetGlossaries,
        activeGlossary: MOCK_GLOSSARY,
        setActiveGlossary: mockSetActiveGlossary,
        updateActiveGlossary: mockUpdateActiveGlossary,
      }));

      renderWithQueryClient(<GlossaryPage {...mockProps} />);

      const handleGlossaryDelete = await screen.findByTestId(
        'handleGlossaryDelete'
      );

      await act(async () => {
        fireEvent.click(handleGlossaryDelete);
      });

      expect(mockSetGlossaries).toHaveBeenLastCalledWith([secondGlossary]);
      expect(mockNavigate).toHaveBeenCalledWith('/glossary/Second%20Glossary');
    });

    it('should navigate to empty glossary path when no glossaries remain after deletion', async () => {
      (
        useGlossaryStoreModule.useGlossaryStore as unknown as jest.Mock
      ).mockImplementation(() => ({
        glossaries: [MOCK_GLOSSARY],
        setGlossaries: mockSetGlossaries,
        activeGlossary: MOCK_GLOSSARY,
        setActiveGlossary: mockSetActiveGlossary,
        updateActiveGlossary: mockUpdateActiveGlossary,
      }));

      renderWithQueryClient(<GlossaryPage {...mockProps} />);

      const handleGlossaryDelete = await screen.findByTestId(
        'handleGlossaryDelete'
      );

      await act(async () => {
        fireEvent.click(handleGlossaryDelete);
      });

      expect(mockSetGlossaries).toHaveBeenLastCalledWith([]);
      expect(mockNavigate).toHaveBeenCalledWith('/glossary');
    });

    it('should filter out deleted glossary from list', async () => {
      const glossary1 = {
        ...MOCK_GLOSSARY,
        id: 'glossary-1',
        name: 'Glossary 1',
        fullyQualifiedName: 'Glossary 1',
      };
      const glossary2 = {
        ...MOCK_GLOSSARY,
        name: 'Glossary 2',
        fullyQualifiedName: 'Glossary 2',
      };
      const glossary3 = {
        ...MOCK_GLOSSARY,
        id: 'glossary-3',
        name: 'Glossary 3',
        fullyQualifiedName: 'Glossary 3',
      };

      (useFqn as jest.Mock).mockReturnValue({ fqn: 'Glossary 2' });
      (
        useGlossaryStoreModule.useGlossaryStore as unknown as jest.Mock
      ).mockImplementation(() => ({
        glossaries: [glossary1, glossary2, glossary3],
        setGlossaries: mockSetGlossaries,
        activeGlossary: glossary2,
        setActiveGlossary: mockSetActiveGlossary,
        updateActiveGlossary: mockUpdateActiveGlossary,
      }));

      renderWithQueryClient(<GlossaryPage {...mockProps} />);

      const handleGlossaryDelete = await screen.findByTestId(
        'handleGlossaryDelete'
      );

      await act(async () => {
        fireEvent.click(handleGlossaryDelete);
      });

      expect(mockSetGlossaries).toHaveBeenLastCalledWith([
        glossary1,
        glossary3,
      ]);
      expect(mockNavigate).toHaveBeenCalledWith('/glossary/Glossary%201');
    });
  });

  it('should pass entity name as pageTitle to withPageLayout', async () => {
    await act(async () => {
      renderWithQueryClient(<GlossaryPage {...mockProps} />);
    });

    expect(ResizableLeftPanels).toHaveBeenCalledWith(
      expect.objectContaining({
        pageTitle: 'Business glossary',
      }),
      expect.anything()
    );
  });
});

describe('GlossaryPage nonexistent glossary FQN', () => {
  const NON_EXISTENT_FQN = 'NonExistentGlossary_1789732487181';

  beforeEach(() => {
    jest.clearAllMocks();
    (useFqn as jest.Mock).mockReturnValue({ fqn: NON_EXISTENT_FQN });
    (getGlossariesByName as jest.Mock).mockRejectedValue({
      response: { status: 404 },
    });
    (
      useGlossaryStoreModule.useGlossaryStore as unknown as jest.Mock
    ).mockImplementation(() => ({
      glossaries: [MOCK_GLOSSARY],
      setGlossaries: mockSetGlossaries,
      activeGlossary: MOCK_GLOSSARY,
      setActiveGlossary: mockSetActiveGlossary,
      updateActiveGlossary: mockUpdateActiveGlossary,
    }));
  });

  it('asks for the permission by FQN while the glossary is still loading', async () => {
    (getGlossariesByName as jest.Mock).mockReturnValueOnce(
      new Promise(() => undefined)
    );

    await act(async () => {
      renderWithQueryClient(<GlossaryPage {...mockProps} />);
    });

    expect(mockGetEntityPermissionByFqn).toHaveBeenCalledWith(
      'glossary',
      NON_EXISTENT_FQN
    );
  });

  it('should fetch the glossary by FQN instead of relying on the list', async () => {
    await act(async () => {
      renderWithQueryClient(<GlossaryPage {...mockProps} />);
    });

    expect(getGlossariesByName).toHaveBeenCalledWith(
      NON_EXISTENT_FQN,
      expect.anything()
    );
  });

  it('should render not-found and not fall back to the first glossary on 404', async () => {
    await act(async () => {
      renderWithQueryClient(<GlossaryPage {...mockProps} />);
    });

    expect(screen.queryByText(/Glossary.component/i)).not.toBeInTheDocument();
    expect(mockSetActiveGlossary).not.toHaveBeenCalled();
    expect(mockNavigate).not.toHaveBeenCalled();
  });
});

describe('GlossaryPage term view refetch', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    (useFqn as jest.Mock).mockReturnValue({ fqn: 'Business glossary.Term' });
  });

  it('keeps the term mounted while its details refetch in the background', async () => {
    const { queryClient } = renderWithQueryClient(
      <GlossaryPage {...mockProps} />
    );

    expect(await screen.findByText(/Glossary.component/i)).toBeInTheDocument();

    let resolveRefetch: ((value: unknown) => void) | undefined;
    (getGlossaryTermByFQN as jest.Mock).mockImplementationOnce(
      () => new Promise((resolve) => (resolveRefetch = resolve))
    );

    await act(async () => {
      queryClient.invalidateQueries({ queryKey: ['glossaryTerm'] });
      // React Query batches observer notifications on a (fake) timer.
      jest.runOnlyPendingTimers();
    });

    expect(getGlossaryTermByFQN).toHaveBeenCalledTimes(2);
    expect(screen.getByText(/Glossary.component/i)).toBeInTheDocument();
    expect(screen.queryByTestId('loader')).not.toBeInTheDocument();

    await act(async () => resolveRefetch?.({ data: MOCK_GLOSSARY }));
  });
});

describe('GlossaryPage without a resource-level glossary view grant', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    (useFqn as jest.Mock).mockReturnValue({ fqn: '' });
    (usePermissionProvider as jest.Mock).mockReturnValue({
      getEntityPermissionByFqn: mockGetEntityPermissionByFqn,
      permissions: {},
    });
  });

  it('fetches the glossary list and renders it', async () => {
    await act(async () => {
      renderWithQueryClient(<GlossaryPage {...mockProps} />);
    });

    expect(getGlossariesList).toHaveBeenCalled();
    expect(screen.getByText(/Glossary.component/i)).toBeInTheDocument();
    expect(
      screen.queryByTestId('permission-error-placeholder')
    ).not.toBeInTheDocument();
  });

  it('shows the empty state when the list API refuses the caller', async () => {
    (getGlossariesList as jest.Mock).mockRejectedValueOnce({
      response: { status: 403 },
    });
    (
      useGlossaryStoreModule.useGlossaryStore as unknown as jest.Mock
    ).mockImplementation(() => ({
      glossaries: [],
      setGlossaries: mockSetGlossaries,
      activeGlossary: undefined,
      setActiveGlossary: mockSetActiveGlossary,
      updateActiveGlossary: mockUpdateActiveGlossary,
    }));

    await act(async () => {
      renderWithQueryClient(<GlossaryPage {...mockProps} />);
    });

    expect(getGlossariesList).toHaveBeenCalled();
    expect(mockSetGlossaries).not.toHaveBeenCalled();
    expect(
      screen.getByText('message.build-your-business-dictionary')
    ).toBeInTheDocument();
    expect(
      screen.queryByTestId('permission-error-placeholder')
    ).not.toBeInTheDocument();
  });
});

describe('GlossaryPage refused entity', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    (usePermissionProvider as jest.Mock).mockReturnValue({
      getEntityPermissionByFqn: mockGetEntityPermissionByFqn,
      permissions: {},
    });
    (
      useGlossaryStoreModule.useGlossaryStore as unknown as jest.Mock
    ).mockImplementation(() => ({
      glossaries: [MOCK_GLOSSARY],
      setGlossaries: mockSetGlossaries,
      activeGlossary: MOCK_GLOSSARY,
      setActiveGlossary: mockSetActiveGlossary,
      updateActiveGlossary: mockUpdateActiveGlossary,
    }));
  });

  it('shows the empty state, not the forbidden page, when the term is refused', async () => {
    (useFqn as jest.Mock).mockReturnValue({ fqn: 'OtherDomain.Term' });
    (getGlossaryTermByFQN as jest.Mock).mockRejectedValueOnce({
      response: { status: 403 },
    });

    await act(async () => {
      renderWithQueryClient(<GlossaryPage {...mockProps} />);
    });

    expect(screen.getByText('message.no-data-available')).toBeInTheDocument();
    expect(screen.queryByText(/Glossary.component/i)).not.toBeInTheDocument();
    expect(mockNavigate).not.toHaveBeenCalled();
  });

  it('keeps the glossary list and shows the empty state when the glossary is refused', async () => {
    (useFqn as jest.Mock).mockReturnValue({ fqn: 'OtherDomainGlossary' });
    (getGlossariesByName as jest.Mock).mockRejectedValueOnce({
      response: { status: 403 },
    });

    await act(async () => {
      renderWithQueryClient(<GlossaryPage {...mockProps} />);
    });

    expect(
      screen.getByTestId('glossary-left-panel-container')
    ).toBeInTheDocument();
    expect(screen.getByText('message.no-data-available')).toBeInTheDocument();
    expect(mockNavigate).not.toHaveBeenCalled();
  });
});

describe('GlossaryPage readable term without a readable glossary', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    (usePermissionProvider as jest.Mock).mockReturnValue({
      getEntityPermissionByFqn: mockGetEntityPermissionByFqn,
      permissions: {},
    });
    (useFqn as jest.Mock).mockReturnValue({ fqn: 'OtherDomain.Term' });
    (getGlossariesList as jest.Mock).mockResolvedValueOnce({
      data: [],
      paging: { total: 0 },
    });
    (
      useGlossaryStoreModule.useGlossaryStore as unknown as jest.Mock
    ).mockImplementation(() => ({
      glossaries: [],
      setGlossaries: mockSetGlossaries,
      activeGlossary: MOCK_GLOSSARY,
      setActiveGlossary: mockSetActiveGlossary,
      updateActiveGlossary: mockUpdateActiveGlossary,
    }));
  });

  it('opens the term instead of the first-run empty state', async () => {
    await act(async () => {
      renderWithQueryClient(<GlossaryPage {...mockProps} />);
    });

    expect(screen.getByText(/Glossary.component/i)).toBeInTheDocument();
    expect(
      screen.queryByText('message.build-your-business-dictionary')
    ).not.toBeInTheDocument();
  });
});
