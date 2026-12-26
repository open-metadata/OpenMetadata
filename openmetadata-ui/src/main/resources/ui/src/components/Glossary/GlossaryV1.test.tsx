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

import {
  act,
  findByText,
  queryByText,
  render,
  waitFor,
} from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { PAGE_SIZE_LARGE } from '../../constants/constants';
import {
  mockedGlossaries,
  mockedGlossaryTerms,
} from '../../mocks/Glossary.mock';
import { getFirstLevelGlossaryTermsPaginated } from '../../rest/glossaryAPI';
import GlossaryV1 from './GlossaryV1.component';
import { GlossaryV1Props } from './GlossaryV1.interfaces';
import { GlossaryFunctionRef } from './useGlossary.store';

const mockSetGlossaryFunctionRef = jest.fn();
const mockSetGlossaryChildTerms = jest.fn();

jest.mock('../../rest/glossaryAPI', () => ({
  ...jest.requireActual('../../rest/glossaryAPI'),
  getFirstLevelGlossaryTermsPaginated: jest.fn(),
}));

const params = {
  glossaryName: 'GlossaryName',
  action: '',
};

const mockFullPermission = {
  Create: true,
  Delete: true,
  ViewAll: true,
  EditAll: true,
  EditDescription: true,
  EditDisplayName: true,
  EditCustomFields: true,
};
const mockGetEntityPermissionByFqn = jest
  .fn()
  .mockReturnValue(mockFullPermission);

jest.mock('../../context/PermissionProvider/PermissionProvider', () => ({
  usePermissionProvider: jest.fn().mockImplementation(() => ({
    getEntityPermissionByFqn: mockGetEntityPermissionByFqn,
    permissions: {
      glossaryTerm: {
        Create: true,
        Delete: true,
        ViewAll: true,
        EditAll: true,
        EditDescription: true,
        EditDisplayName: true,
        EditCustomFields: true,
      },
      glossary: {
        Create: true,
        Delete: true,
        ViewAll: true,
        EditAll: true,
        EditDescription: true,
        EditDisplayName: true,
        EditCustomFields: true,
      },
    },
  })),
}));

jest.mock('../../utils/PermissionsUtils', () => ({
  ...jest.requireActual('../../utils/PermissionsUtils'),
  checkPermission: jest.fn().mockReturnValue(true),
  DEFAULT_ENTITY_PERMISSION: {
    Create: true,
    Delete: true,
    ViewAll: true,
    EditAll: true,
    EditDescription: true,
    EditDisplayName: true,
    EditCustomFields: true,
  },
}));

jest.mock('react-router-dom', () => ({
  useParams: jest.fn().mockImplementation(() => params),
  Link: jest
    .fn()
    .mockImplementation(({ children }) => <a href="/">{children}</a>),
  useNavigate: jest.fn().mockReturnValue(jest.fn()),
  useLocation: jest.fn().mockImplementation(() => ({ pathname: 'mockPath' })),
}));

jest.mock('./GlossaryDetails/GlossaryDetails.component', () => {
  return jest.fn().mockReturnValue(<>Glossary-Details component</>);
});

jest.mock('./GlossaryTerms/GlossaryTermsV1.component', () => {
  const { useGenericContext } = jest.requireActual(
    '../Customization/GenericProvider/GenericContext'
  );

  return jest.fn().mockImplementation(() => {
    const { permissions } = useGenericContext();

    return (
      <>
        Glossary-Term component
        <span data-testid="term-edit-all">{`EditAll:${permissions.EditAll}`}</span>
      </>
    );
  });
});

jest.mock('../common/TitleBreadcrumb/TitleBreadcrumb.component', () => {
  return jest.fn().mockReturnValue(<>TitleBreadcrumb</>);
});

jest.mock('../common/TitleBreadcrumb/TitleBreadcrumb.component', () =>
  jest.fn().mockReturnValue(<div>Breadcrumb</div>)
);

jest.mock('../common/ProfilePicture/ProfilePicture', () =>
  jest.fn().mockReturnValue(<span>U</span>)
);

jest.mock('../ActivityFeed/FeedEditor/FeedEditor', () => {
  return jest.fn().mockReturnValue(<p>FeedEditor</p>);
});

jest.mock('../../components/AppRouter/withActivityFeed', () => ({
  withActivityFeed: jest.fn().mockImplementation((component) => component),
}));
const mockUseEntityPermissions = jest
  .fn()
  .mockReturnValue({ canCreateProperty: false });

jest.mock('../../hooks/useEntityPermissions/useEntityPermissions', () => ({
  useEntityPermissions: (...args: unknown[]) =>
    mockUseEntityPermissions(...args),
}));

jest.mock('./GlossaryTermDrawer/GlossaryTermDrawer', () =>
  jest
    .fn()
    .mockImplementation(({ canCreateProperty }) => (
      <div data-testid="term-drawer">{`canCreateProperty:${canCreateProperty}`}</div>
    ))
);

let mockActiveGlossary: { id: string } = mockedGlossaryTerms[0];

jest.mock('./useGlossary.store', () => ({
  useGlossaryStore: jest.fn().mockImplementation(() => ({
    activeGlossary: mockActiveGlossary,
    updateActiveGlossary: jest.fn(),
    setGlossaryFunctionRef: mockSetGlossaryFunctionRef,
    termsLoading: false,
    setTermsLoading: jest.fn(),
    glossaryChildTerms: [],
    setGlossaryChildTerms: mockSetGlossaryChildTerms,
    insertNewGlossaryTermToChildTerms: jest.fn(),
  })),
}));

jest.mock(
  '../../context/RuleEnforcementProvider/RuleEnforcementProvider',
  () => ({
    useRuleEnforcementProvider: jest.fn().mockImplementation(() => ({
      fetchRulesForEntity: jest.fn(),
      getRulesForEntity: jest.fn(),
      getEntityRuleValidation: jest.fn(),
    })),
  })
);

jest.mock('../../hooks/useCustomPages', () => ({
  useCustomPages: jest.fn().mockReturnValue({
    customizedPage: null,
    navigation: null,
    isLoading: false,
  }),
}));

const mockProps: GlossaryV1Props = {
  selectedData: mockedGlossaries[0],
  isGlossaryActive: true,
  onGlossaryTermUpdate: jest.fn(),
  updateGlossary: jest.fn(),
  onGlossaryDelete: jest.fn(),
  onGlossaryTermDelete: jest.fn(),
  isVersionsView: false,
  isSummaryPanelOpen: false,
};

describe('Test Glossary component', () => {
  it('Should render Glossary-details', async () => {
    const { container } = render(<GlossaryV1 {...mockProps} />, {
      wrapper: MemoryRouter,
    });

    const glossaryDetails = await findByText(
      container,
      /Glossary-Details component/i
    );

    const glossaryTerm = await queryByText(
      container,
      /Glossary-Term component/i
    );

    expect(glossaryDetails).toBeInTheDocument();
    expect(glossaryTerm).not.toBeInTheDocument();
  });

  it('Should render Glossary-term', async () => {
    const { container } = render(
      <GlossaryV1
        {...mockProps}
        isGlossaryActive={false}
        selectedData={mockedGlossaryTerms[0]}
      />,
      {
        wrapper: MemoryRouter,
      }
    );

    const glossaryTerm = await findByText(
      container,
      /Glossary-Term component/i
    );

    const glossaryDetails = await queryByText(
      container,
      /Glossary-Details component/i
    );

    expect(glossaryTerm).toBeInTheDocument();
    expect(glossaryDetails).not.toBeInTheDocument();
  });

  it('renders a term without waiting for, or requesting, its child terms', async () => {
    // A request that never settles: the term must render regardless.
    (getFirstLevelGlossaryTermsPaginated as jest.Mock).mockReturnValue(
      new Promise(() => undefined)
    );

    const { container } = render(
      <GlossaryV1
        {...mockProps}
        isGlossaryActive={false}
        selectedData={mockedGlossaryTerms[0]}
      />,
      { wrapper: MemoryRouter }
    );

    expect(
      await findByText(container, /Glossary-Term component/i)
    ).toBeInTheDocument();
    expect(getFirstLevelGlossaryTermsPaginated).not.toHaveBeenCalled();
  });

  it('refreshGlossaryTerms reloads the first page of the active entity into the store', async () => {
    const terms = [{ fullyQualifiedName: 'child' }];
    (getFirstLevelGlossaryTermsPaginated as jest.Mock).mockResolvedValue({
      data: terms,
      paging: { total: 1 },
    });

    render(<GlossaryV1 {...mockProps} />, { wrapper: MemoryRouter });

    await waitFor(() => expect(mockSetGlossaryFunctionRef).toHaveBeenCalled());
    const functionRef: GlossaryFunctionRef =
      mockSetGlossaryFunctionRef.mock.calls.at(-1)[0];

    await act(async () => {
      await functionRef.refreshGlossaryTerms();
    });

    expect(getFirstLevelGlossaryTermsPaginated).toHaveBeenCalledWith(
      mockedGlossaryTerms[0].fullyQualifiedName,
      PAGE_SIZE_LARGE
    );
    expect(mockSetGlossaryChildTerms).toHaveBeenLastCalledWith(terms);
  });

  describe('add child term drawer', () => {
    const rowTerm = {
      ...mockedGlossaryTerms[0],
      fullyQualifiedName: 'Glossary.RowTerm',
    };

    const openDrawerFor = async (term?: typeof rowTerm) => {
      const { container } = render(<GlossaryV1 {...mockProps} />, {
        wrapper: MemoryRouter,
      });
      await findByText(container, /Glossary-Details component/i);
      const { onAddGlossaryTerm } = mockSetGlossaryFunctionRef.mock.calls.at(
        -1
      )?.[0] as { onAddGlossaryTerm: (term?: typeof rowTerm) => void };
      act(() => onAddGlossaryTerm(term));

      return container;
    };

    beforeEach(() => {
      mockSetGlossaryFunctionRef.mockClear();
      mockUseEntityPermissions.mockReset();
      mockUseEntityPermissions.mockReturnValue({ canCreateProperty: false });
    });

    it('uses the permission of the row term the child is added under', async () => {
      mockUseEntityPermissions.mockReturnValue({ canCreateProperty: false });

      const container = await openDrawerFor(rowTerm);

      expect(
        await findByText(container, 'canCreateProperty:false')
      ).toBeInTheDocument();
      expect(mockUseEntityPermissions).toHaveBeenCalledWith(
        'glossaryTerm',
        'Glossary.RowTerm',
        expect.objectContaining({ enabled: true })
      );
    });

    it('grants property creation when the row term allows it even if the open glossary does not', async () => {
      mockUseEntityPermissions.mockReturnValue({ canCreateProperty: true });

      const container = await openDrawerFor(rowTerm);

      expect(
        await findByText(container, 'canCreateProperty:true')
      ).toBeInTheDocument();
    });

    it('uses the open glossary permission when the child is added from the header', async () => {
      mockUseEntityPermissions.mockReturnValue({ canCreateProperty: false });

      const container = await openDrawerFor(undefined);

      expect(
        await findByText(container, /canCreateProperty:/)
      ).toBeInTheDocument();
      expect(
        queryByText(container, 'canCreateProperty:false')
      ).not.toBeInTheDocument();
    });
  });
});

describe('Glossary term permission', () => {
  const otherTerm = {
    ...mockedGlossaryTerms[0],
    id: 'other-term-id',
    fullyQualifiedName: 'Business Glossary.Other',
  };

  afterEach(() => {
    mockActiveGlossary = mockedGlossaryTerms[0];
    mockGetEntityPermissionByFqn.mockReset();
    mockGetEntityPermissionByFqn.mockReturnValue(mockFullPermission);
  });

  it('does not ask for a term permission while the page still holds the glossary', async () => {
    // The URL already points at a term, but the term has not loaded yet.
    mockActiveGlossary = mockedGlossaries[0];
    const { container, rerender } = render(
      <GlossaryV1
        {...mockProps}
        isGlossaryActive={false}
        selectedData={mockedGlossaries[0]}
      />,
      { wrapper: MemoryRouter }
    );

    expect(mockGetEntityPermissionByFqn).not.toHaveBeenCalled();

    mockActiveGlossary = mockedGlossaryTerms[0];
    rerender(
      <GlossaryV1
        {...mockProps}
        isGlossaryActive={false}
        selectedData={mockedGlossaryTerms[0]}
      />
    );

    expect(await findByText(container, 'EditAll:true')).toBeInTheDocument();
    expect(mockGetEntityPermissionByFqn).toHaveBeenCalledTimes(1);
    expect(mockGetEntityPermissionByFqn).toHaveBeenCalledWith(
      'glossaryTerm',
      mockedGlossaryTerms[0].fullyQualifiedName
    );
  });

  it('asks for the term permission once the term loads, even if the store id is unchanged', async () => {
    const { container, rerender } = render(
      <GlossaryV1
        {...mockProps}
        isGlossaryActive={false}
        selectedData={mockedGlossaries[0]}
      />,
      { wrapper: MemoryRouter }
    );

    expect(mockGetEntityPermissionByFqn).not.toHaveBeenCalled();

    rerender(
      <GlossaryV1
        {...mockProps}
        isGlossaryActive={false}
        selectedData={mockedGlossaryTerms[0]}
      />
    );

    expect(await findByText(container, 'EditAll:true')).toBeInTheDocument();
    expect(mockGetEntityPermissionByFqn).toHaveBeenCalledWith(
      'glossaryTerm',
      mockedGlossaryTerms[0].fullyQualifiedName
    );
  });

  it('keeps the newest term permission when an older request finishes later', async () => {
    let resolveFirst: (value: typeof mockFullPermission) => void = jest.fn();
    mockGetEntityPermissionByFqn
      .mockReturnValueOnce(
        new Promise((resolve) => {
          resolveFirst = resolve;
        })
      )
      .mockResolvedValueOnce(mockFullPermission);

    const { container, rerender } = render(
      <GlossaryV1
        {...mockProps}
        isGlossaryActive={false}
        selectedData={mockedGlossaryTerms[0]}
      />,
      { wrapper: MemoryRouter }
    );

    mockActiveGlossary = otherTerm;
    rerender(
      <GlossaryV1
        {...mockProps}
        isGlossaryActive={false}
        selectedData={otherTerm}
      />
    );

    expect(await findByText(container, 'EditAll:true')).toBeInTheDocument();

    await act(async () => {
      resolveFirst({ ...mockFullPermission, EditAll: false });
    });

    expect(await findByText(container, 'EditAll:true')).toBeInTheDocument();
    expect(queryByText(container, 'EditAll:false')).not.toBeInTheDocument();
  });
});
