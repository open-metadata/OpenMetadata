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

import { render, screen, within } from '@testing-library/react';
import { OperationPermission } from '../../../context/PermissionProvider/PermissionProvider.interface';
import { EntityTabs, EntityType } from '../../../enums/entity.enum';
import { EntityReference } from '../../../generated/entity/type';
import { useIsAiMode } from '../../../hooks/useAppMode';
import { useEntityFeedCounts } from '../../../hooks/useEntityFeedCounts';
import {
  mockedGlossaryTerms,
  MOCK_ASSETS_DATA,
  MOCK_PERMISSIONS,
} from '../../../mocks/Glossary.mock';
import { searchQuery } from '../../../rest/searchAPI';
import glossaryTermClassBase from '../../../utils/Glossary/GlossaryTermClassBase';
import { useRequiredParams } from '../../../utils/useRequiredParams';
import { useGenericContext } from '../../Customization/GenericProvider/GenericContext';
import GlossaryTerms from './GlossaryTermsV1.component';

const mockPush = jest.fn();

jest.mock('../../../hooks/useAppMode', () => ({
  ...jest.requireActual('../../../hooks/useAppMode'),
  useIsAiMode: jest.fn().mockReturnValue(false),
}));

jest.mock('../../../hooks/useEntityFeedCounts', () => ({
  useEntityFeedCounts: jest.fn().mockReturnValue({
    feedCount: jest.requireActual('../../../constants/entity.constants')
      .FEED_COUNT_INITIAL_DATA,
    getEntityFeedCount: jest.fn(),
    handleFeedCount: jest.fn(),
  }),
}));

jest.mock('react-router-dom', () => ({
  ...jest.requireActual('react-router-dom'),
  useNavigate: jest.fn().mockImplementation(() => mockPush),
}));

jest.mock('../../../utils/useRequiredParams', () => ({
  useRequiredParams: jest.fn().mockReturnValue({
    tab: undefined,
    version: 'glossaryVersion',
  }),
}));

jest.mock('../../../hooks/useFqn', () => ({
  useFqn: jest.fn().mockReturnValue({ fqn: 'glossaryTerm' }),
}));

jest.mock(
  '../../ActivityFeed/ActivityFeedTab/ActivityFeedTab.component',
  () => ({
    ActivityFeedTab: jest
      .fn()
      .mockImplementation(() => <p>testActivityFeedTab</p>),
  })
);

jest.mock('../../../rest/searchAPI', () => ({
  searchQuery: jest.fn().mockResolvedValue({
    hits: {
      hits: MOCK_ASSETS_DATA.data?.hits?.hits || [],
      total: { value: MOCK_ASSETS_DATA.data?.hits?.total?.value || 0 },
    },
  }),
}));

jest.mock('./tabs/AssetsTabs.component', () =>
  jest.fn().mockReturnValue(<div>AssetsTabs</div>)
);
jest.mock('../GlossaryTermTab/GlossaryTermTab.component', () =>
  jest.fn().mockReturnValue(<div>GlossaryTermTab</div>)
);
jest.mock('../GlossaryHeader/GlossaryHeader.component', () =>
  jest.fn().mockReturnValue(<div>GlossaryHeader.component</div>)
);
jest.mock(
  '../../governance/glossary/GlossaryReview/GlossaryTermAiDraftNotice',
  () => jest.fn().mockReturnValue(<div data-testid="ai-draft-notice" />)
);
jest.mock('../../Customization/GenericTab/GenericTab', () => ({
  GenericTab: jest.fn().mockImplementation(() => <div>GenericTab</div>),
}));
const mockProps = {
  isSummaryPanelOpen: false,
  permissions: {
    Create: true,
    Delete: true,
    ViewAll: true,
    EditAll: true,
    EditDescription: true,
    EditDisplayName: true,
    EditCustomFields: true,
  } as OperationPermission,
  glossaryTerm: {
    ...mockedGlossaryTerms[0],
    children: mockedGlossaryTerms[0].children?.map(
      (child: {
        id: string;
        name: string;
        displayName: string;
        description: string;
        fullyQualifiedName: string;
        deleted?: boolean;
      }) =>
        ({
          id: child.id,
          name: child.name,
          displayName: child.displayName,
          description: child.description,
          fullyQualifiedName: child.fullyQualifiedName,
          type: 'glossaryTerm', // Required field for EntityReference
          deleted: child.deleted || false,
        } as EntityReference)
    ),
  },
  termsLoading: false,
  handleGlossaryTermUpdate: jest.fn(),
  onRelatedTermClick: jest.fn(),
  handleGlossaryTermDelete: jest.fn(),
  refreshGlossaryTerms: jest.fn(),
  refreshActiveGlossaryTerm: jest.fn(),
  onAddGlossaryTerm: jest.fn(),
  onEditGlossaryTerm: jest.fn(),
  onThreadLinkSelect: jest.fn(),
  isTabExpanded: false,
  toggleTabExpanded: jest.fn(),
};

jest.mock('../../../hooks/useCustomPages', () => ({
  useCustomPages: jest
    .fn()
    .mockReturnValue({ customizedPage: null, isLoading: false }),
}));

jest.mock('../../../utils/CustomizePage/CustomizePageEntityTabUtils', () => ({
  checkIfExpandViewSupported: jest.fn().mockReturnValue(false),
  getDetailsTabWithNewLabel: jest.fn().mockImplementation((items) => items),
  getRenderedActiveTab: jest.requireActual(
    '../../../utils/CustomizePage/CustomizePageEntityTabUtils'
  ).getRenderedActiveTab,
  getTabLabelMapFromTabs: jest.fn().mockReturnValue({}),
}));

jest.mock('../useGlossary.store', () => ({
  useGlossaryStore: jest.fn().mockReturnValue({ onAddGlossaryTerm: jest.fn() }),
}));

jest.mock('../../Customization/GenericProvider/GenericContext', () => ({
  ...jest.requireActual('../../Customization/GenericProvider/GenericContext'),
  useGenericContext: jest.fn().mockImplementation(() => ({
    permissions: MOCK_PERMISSIONS,
  })),
}));

jest.mock('../../Customization/GenericProvider/GenericProvider', () => ({
  GenericProvider: jest.fn().mockImplementation(({ children }) => children),
}));

describe('Test Glossary-term component', () => {
  it('Should render overview tab when activeTab is undefined', async () => {
    render(<GlossaryTerms {...mockProps} />);

    expect(screen.getByTestId('glossary-term')).toBeInTheDocument();

    const tabs = await screen.findAllByRole('tab');

    expect(tabs).toHaveLength(7);
    expect(tabs[0].textContent).toBe('label.overview');

    tabs
      .filter((tab) => tab.textContent !== 'label.overview')
      .forEach((tab) => {
        expect(tab).not.toHaveAttribute('aria-selected', 'true');
      });

    expect(mockPush).not.toHaveBeenCalled();
    expect(
      within(screen.getByRole('tabpanel')).getByTestId('ai-draft-notice')
    ).toBeInTheDocument();
  });

  it('Should render GlossaryTermTab component', async () => {
    const useRequiredParamsMock = useRequiredParams as jest.Mock;
    useRequiredParamsMock.mockReturnValue({
      tab: EntityTabs.GLOSSARY_TERMS,
      version: 'glossaryVersion',
    });

    render(<GlossaryTerms {...mockProps} />);

    const tabs = await screen.findAllByRole('tab');

    expect(await screen.findByText('GlossaryTermTab')).toBeInTheDocument();

    expect(tabs).toHaveLength(7);
    expect(tabs.map((tab) => tab.textContent)).toStrictEqual([
      'label.overview',
      'label.glossary-term-plural2',
      'label.asset-plural0',
      'label.activity-feed-and-task-plural0',
      'label.relations-graph',
      'label.custom-property-plural',
      'label.data-observability',
    ]);
    expect(screen.queryByTestId('ai-draft-notice')).not.toBeInTheDocument();
  });

  it('should call getGlossaryTermDetailPageTabs without onExtensionUpdate', async () => {
    const spy = jest.spyOn(
      glossaryTermClassBase,
      'getGlossaryTermDetailPageTabs'
    );
    const useRequiredParamsMock = useRequiredParams as jest.Mock;
    useRequiredParamsMock.mockReturnValue({
      tab: EntityTabs.OVERVIEW,
      version: undefined,
    });

    render(<GlossaryTerms {...mockProps} />);

    await screen.findByTestId('glossary-term');

    expect(spy).toHaveBeenCalled();
    expect(spy.mock.calls[0][0]).not.toHaveProperty('onExtensionUpdate');

    spy.mockRestore();
  });

  it('should fetch feed counts on mount when not in version view', async () => {
    const useRequiredParamsMock = useRequiredParams as jest.Mock;
    useRequiredParamsMock.mockReturnValue({
      tab: EntityTabs.OVERVIEW,
      version: undefined,
    });

    render(<GlossaryTerms {...mockProps} isVersionView={false} />);

    await screen.findByTestId('glossary-term');

    expect(useEntityFeedCounts).toHaveBeenCalledWith(
      EntityType.GLOSSARY_TERM,
      mockProps.glossaryTerm.fullyQualifiedName,
      { enabled: true }
    );
  });

  it('should not fetch feed counts when in version view', async () => {
    const useRequiredParamsMock = useRequiredParams as jest.Mock;
    useRequiredParamsMock.mockReturnValue({
      tab: EntityTabs.OVERVIEW,
      version: '0.1',
    });

    render(<GlossaryTerms {...mockProps} isVersionView />);

    await screen.findByTestId('glossary-term');

    expect(useEntityFeedCounts).toHaveBeenCalledWith(
      EntityType.GLOSSARY_TERM,
      mockProps.glossaryTerm.fullyQualifiedName,
      { enabled: false }
    );
  });

  it('searches for the term’s assets only while its page is open', () => {
    jest.useFakeTimers();
    try {
      (searchQuery as jest.Mock).mockClear();
      // One page left before the asset search fires, one that stays.
      render(<GlossaryTerms {...mockProps} />).unmount();
      render(<GlossaryTerms {...mockProps} />);

      jest.advanceTimersByTime(500);

      expect(searchQuery).toHaveBeenCalledTimes(1);
    } finally {
      jest.useRealTimers();
    }
  });
});

describe('GlossaryTermsV1 Activity Feeds & Tasks panel', () => {
  beforeEach(() => {
    (useRequiredParams as jest.Mock).mockReturnValue({
      tab: EntityTabs.ACTIVITY_FEED,
      version: undefined,
    });
  });

  afterEach(() => {
    (useIsAiMode as jest.Mock).mockReturnValue(false);
  });

  it.each([
    { mode: 'AI', isAiMode: true, scrollsInPanel: false },
    { mode: 'classic', isAiMode: false, scrollsInPanel: true },
  ])(
    'in $mode mode, scrolls the feed inside its panel: $scrollsInPanel',
    async ({ isAiMode, scrollsInPanel }) => {
      (useIsAiMode as jest.Mock).mockReturnValue(isAiMode);

      render(<GlossaryTerms {...mockProps} />);

      const panel = await screen.findByRole('tabpanel');

      expect(panel.classList.contains('tw:overflow-y-auto')).toBe(
        scrollsInPanel
      );
    }
  );
});

describe('GlossaryTermsV1 ViewCustomFields permission', () => {
  const renderWithPermissions = (permissions: OperationPermission) => {
    (useGenericContext as jest.Mock).mockReturnValue({ permissions });
    const tabsSpy = jest.spyOn(
      glossaryTermClassBase,
      'getGlossaryTermDetailPageTabs'
    );
    render(<GlossaryTerms {...mockProps} />);

    return tabsSpy;
  };

  afterEach(() => {
    jest.restoreAllMocks();
    (useGenericContext as jest.Mock).mockReturnValue({
      permissions: MOCK_PERMISSIONS,
    });
  });

  it('should grant custom properties viewing on ViewCustomFields', () => {
    const tabsSpy = renderWithPermissions({
      ViewCustomFields: true,
    } as OperationPermission);

    expect(tabsSpy).toHaveBeenCalledWith(
      expect.objectContaining({ viewCustomPropertiesPermission: true })
    );
  });

  it('should let a denied ViewCustomFields beat ViewAll', () => {
    const tabsSpy = renderWithPermissions({
      ViewAll: true,
      ViewCustomFields: false,
    } as OperationPermission);

    expect(tabsSpy).toHaveBeenCalledWith(
      expect.objectContaining({ viewCustomPropertiesPermission: false })
    );
  });
});
