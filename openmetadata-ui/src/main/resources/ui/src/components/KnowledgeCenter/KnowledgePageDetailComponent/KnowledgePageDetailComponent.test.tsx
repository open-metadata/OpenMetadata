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
import { act, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { OperationPermission } from '../../../context/PermissionProvider/PermissionProvider.interface';
import { EntityTabs, EntityType } from '../../../enums/entity.enum';
import { ResourceEntity } from '../../../enums/permissions.enum';
import { useArticleDraftStore } from '../../../hooks/useArticleDraftStore';
import { ContentChangeState } from '../../../interface/knowledge-center.interface';
import { ENTITY_PERMISSIONS } from '../../../mocks/Permissions.mock';
import {
  getKnowledgePageByFqn,
  patchKnowledgePage,
  updateKnowledgePageVote,
} from '../../../rest/knowledgeCenterAPI';
import { getDerivedPermissionFlags } from '../../../utils/PermissionDerivation';
import { showErrorToast } from '../../../utils/ToastUtils';
import BlockEditor from '../../BlockEditor/BlockEditor';
import KnowledgePageDetailRightPanel from '../KnowledgePageDetailRightPanel/KnowledgePageDetailRightPanel';
import KnowledgePageDetailComponent from './KnowledgePageDetailComponent';

// KnowledgePageDetailComponent.tsx had ZERO existing test coverage before this conversion
// (Task 8 Batch 2). This is a minimal permission-focused characterization suite, not a full
// render suite for the component's many other features (voting, follow, drafts, activity
// feed, related entities) — matching the precedent DomainDetails.component.test.tsx set in
// Task 8 Batch 1 for the same "no prior coverage" situation.

const MOCK_KNOWLEDGE_PAGE = {
  id: 'kp-id-1',
  name: 'test-page',
  fullyQualifiedName: 'test.page.fqn',
  displayName: 'Test Page',
  description: 'test description',
  version: 0.1,
  updatedAt: 0,
  updatedBy: 'admin',
  href: '',
  pageType: 'Article',
  page: { publicationDate: '2026-10-19T00:00:00.000Z', relatedArticles: [] },
  deleted: false,
};

const mockUseEntityPermissions = jest.fn();
let mockRouteTab: string | undefined;
let mockRouteFqn = 'test.page.fqn';

const setMockPermissions = (
  overrides: Partial<OperationPermission> = {},
  {
    isLoading = false,
    error = null as unknown,
    deleted = false,
  }: { isLoading?: boolean; error?: unknown; deleted?: boolean } = {}
) => {
  const permissions = overrides as OperationPermission;
  mockUseEntityPermissions.mockReturnValue({
    permissions,
    isLoading,
    error,
    refresh: jest.fn(),
    ...getDerivedPermissionFlags(permissions, deleted),
  });
};

jest.mock('../../../hooks/useEntityPermissions/useEntityPermissions', () => ({
  useEntityPermissions: (...args: unknown[]) =>
    mockUseEntityPermissions(...args),
}));

jest.mock('../../../utils/useRequiredParams', () => ({
  useRequiredParams: () => ({ fqn: mockRouteFqn, tab: mockRouteTab }),
}));

jest.mock('../../../hooks/useApplicationStore', () => ({
  useApplicationStore: jest
    .fn()
    .mockReturnValue({ currentUser: { id: 'user-1' } }),
}));

jest.mock('../../../hooks/useArticleDraftStore', () => ({
  useArticleDraftStore: jest.fn().mockReturnValue({
    setDraft: jest.fn(),
    removeDraft: jest.fn(),
    getDraft: jest.fn().mockReturnValue(undefined),
  }),
}));

jest.mock('../../../hooks/currentUserStore/useCurrentUserStore', () => ({
  useCurrentUserPreferences: jest.fn().mockReturnValue({
    preferences: { recentlyViewedQuickLinks: [] },
  }),
}));

// mockImplementation (not mockResolvedValue) — mockResolvedValue would read
// MOCK_KNOWLEDGE_PAGE eagerly at factory-execution time, which (per jest's mock-hoisting)
// runs before this file's own top-level `const` statements — a lazy closure avoids the TDZ
// crash (same gotcha noted in task-8B1-report.md).
jest.mock('../../../rest/knowledgeCenterAPI', () => ({
  getKnowledgePageByFqn: jest
    .fn()
    .mockImplementation(() => Promise.resolve(MOCK_KNOWLEDGE_PAGE)),
  patchKnowledgePage: jest.fn(),
  followKnowledgePage: jest.fn(),
  unFollowKnowledgePage: jest.fn(),
  updateKnowledgePageVote: jest.fn(),
}));

jest.mock('../../../utils/KnowledgePageUtils', () => ({
  addToKnowledgeCenterRecentViewed: jest.fn(),
  updateKnowledgeCenterRecentViewed: jest.fn(),
}));

jest.mock('../../../hooks/useEntityFeedCounts', () => ({
  useEntityFeedCounts: jest.fn().mockReturnValue({
    feedCount: jest.requireActual('../../../constants/entity.constants')
      .FEED_COUNT_INITIAL_DATA,
    getEntityFeedCount: jest.fn(),
    handleFeedCount: jest.fn(),
  }),
}));

jest.mock('../../../utils/TagClassBase', () => ({
  __esModule: true,
  default: { setFilterClassification: jest.fn() },
}));

jest.mock(
  '../KnowledgePageDetailRightPanel/KnowledgePageDetailRightPanel',
  () => jest.fn().mockReturnValue(null)
);

jest.mock('../../Customization/GenericProvider/GenericProvider', () => ({
  GenericProvider: jest
    .fn()
    .mockImplementation(({ children }) => <div>{children}</div>),
}));

jest.mock(
  '../../ActivityFeed/ActivityFeedTab/ActivityFeedTab.component',
  () => ({
    ActivityFeedTab: jest.fn().mockReturnValue(null),
  })
);

jest.mock('../../ActivityFeed/ActivityThreadPanel/ActivityThreadPanel', () =>
  jest.fn().mockReturnValue(null)
);

jest.mock(
  '../../common/EntityDescription/EntityAttachmentProvider/EntityAttachmentProvider',
  () => ({
    EntityAttachmentProvider: jest
      .fn()
      .mockImplementation(({ children }) => <div>{children}</div>),
  })
);

// Captures the `readOnly` prop directly rather than exercising the real title input.
jest.mock('../TitleComponent/TitleComponent', () => ({
  TitleComponent: jest
    .fn()
    .mockImplementation(({ readOnly }) => (
      <div data-read-only={String(Boolean(readOnly))} data-testid="title" />
    )),
}));

// Captures the `editable` prop directly — same technique as TitleComponent above.
jest.mock('../../BlockEditor/BlockEditor', () => ({
  __esModule: true,
  default: jest
    .fn()
    .mockImplementation(({ editable }) => (
      <div
        data-editable={String(Boolean(editable))}
        data-testid="block-editor"
      />
    )),
}));

const mockCustomPropertyTable = jest.fn();

jest.mock('../../common/CustomPropertyTable/CustomPropertyTable', () => ({
  CustomPropertyTable: (props: Record<string, unknown>) => {
    mockCustomPropertyTable(props);

    return <div data-testid="custom-property-table" />;
  },
}));

jest.mock(
  '../../common/DomainMismatchAlert/DomainMismatchAlert.component',
  () => ({
    DomainMismatchAlert: ({
      entityId,
      domains,
    }: {
      entityId: string;
      domains?: { fullyQualifiedName: string }[];
    }) => (
      <div data-entity-id={entityId} data-testid="domain-mismatch-alert">
        {domains?.map((domain) => domain.fullyQualifiedName).join(',')}
      </div>
    ),
  })
);

const lastProps = (component: unknown) =>
  (component as jest.Mock).mock.calls.at(-1)[0];

const renderComponent = (onPageChange = jest.fn()) =>
  render(<KnowledgePageDetailComponent onPageChange={onPageChange} />, {
    wrapper: MemoryRouter,
  });

describe('KnowledgePageDetailComponent permissions', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    setMockPermissions({ ...ENTITY_PERMISSIONS, ViewBasic: true });
  });

  // Guardrail: this component owns the single useEntityPermissions call whose raw
  // `permissions` object feeds GenericProvider/KnowledgePageDetailRightPanel — see
  // TableDetailsPageV1.test.tsx's afterEach for the general rationale.
  afterEach(() => {
    const calls = mockUseEntityPermissions.mock.calls;
    if (calls.length === 0) {
      return;
    }
    const [expectedResource, expectedIdentifier] = calls[0];
    calls.forEach(([resource, identifier]) => {
      expect(resource).toBe(expectedResource);
      expect(identifier).toEqual(expectedIdentifier);
    });
  });

  it('renders the domain mismatch alert with the article domains', async () => {
    (getKnowledgePageByFqn as jest.Mock).mockImplementationOnce(() =>
      Promise.resolve({
        ...MOCK_KNOWLEDGE_PAGE,
        domains: [{ id: 'd1', type: 'domain', fullyQualifiedName: 'Beta' }],
      })
    );

    renderComponent();

    const alert = await screen.findByTestId('domain-mismatch-alert');

    expect(alert).toHaveTextContent('Beta');
    expect(alert).toHaveAttribute('data-entity-id', MOCK_KNOWLEDGE_PAGE.id);
  });

  it('fetches permissions for the knowledge page fqn', async () => {
    renderComponent();

    await waitFor(() => {
      expect(mockUseEntityPermissions).toHaveBeenCalledWith(
        ResourceEntity.KNOWLEDGE_PAGE,
        'test.page.fqn',
        { deleted: false }
      );
    });
  });

  it('shows the permission-fetch error toast when the hook reports an error', async () => {
    setMockPermissions(
      { ...ENTITY_PERMISSIONS, ViewBasic: true },
      { error: new Error('permission fetch failed') }
    );

    renderComponent();

    // Preserved verbatim from the old fetchPermission catch: a bare
    // showErrorToast(error as AxiosError) call, no translated message.
    await waitFor(() => {
      expect(showErrorToast).toHaveBeenCalledWith(expect.any(Error));
    });
  });

  it('shows the permission ErrorPlaceHolder when view access is denied', async () => {
    setMockPermissions({
      ...ENTITY_PERMISSIONS,
      ViewBasic: false,
      ViewAll: false,
    });

    renderComponent();

    // `permission-error-placeholder` was the old ErrorPlaceHolder's testid; the
    // component now renders the core EmptyPlaceholder (base commit fa824bf1b4's
    // placeholder migration), which doesn't set that testid — assert on its
    // access-denied copy instead (see EmptyPlaceholderVariants.test.tsx precedent).
    await waitFor(() => {
      expect(screen.getByText('label.access-denied')).toBeInTheDocument();
    });

    expect(screen.queryByTestId('title')).not.toBeInTheDocument();
  });

  it('wires canEditDescription/canEditDisplayName into BlockEditor.editable and TitleComponent.readOnly when granted', async () => {
    setMockPermissions({
      ...ENTITY_PERMISSIONS,
      ViewBasic: true,
      EditAll: true,
    });

    renderComponent();

    await waitFor(() => {
      expect(screen.getByTestId('title')).toHaveAttribute(
        'data-read-only',
        'false'
      );
    });

    expect(screen.getByTestId('block-editor')).toHaveAttribute(
      'data-editable',
      'true'
    );
  });

  it('locks BlockEditor/TitleComponent when edit permissions are denied', async () => {
    setMockPermissions({
      ...ENTITY_PERMISSIONS,
      ViewBasic: true,
      EditAll: false,
      EditDescription: false,
      EditDisplayName: false,
    });

    renderComponent();

    await waitFor(() => {
      expect(screen.getByTestId('title')).toHaveAttribute(
        'data-read-only',
        'true'
      );
    });

    expect(screen.getByTestId('block-editor')).toHaveAttribute(
      'data-editable',
      'false'
    );
  });
});

describe('KnowledgePageDetailComponent custom properties', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockRouteTab = EntityTabs.CUSTOM_PROPERTIES;
    setMockPermissions({
      ...ENTITY_PERMISSIONS,
      ViewBasic: true,
      EditCustomFields: true,
      ViewCustomFields: true,
    });
  });

  afterEach(() => {
    mockRouteTab = undefined;
  });

  it('requests the extension field with the article', async () => {
    renderComponent();

    await waitFor(() => {
      expect(getKnowledgePageByFqn).toHaveBeenCalledWith('test.page.fqn', {
        fields: expect.stringContaining('extension'),
      });
    });
  });

  it('requests whether the article was never extracted, for its status badge', async () => {
    renderComponent();

    await waitFor(() => {
      expect(getKnowledgePageByFqn).toHaveBeenCalledWith('test.page.fqn', {
        fields: expect.stringContaining('neverExtracted'),
      });
    });
  });

  it('renders the custom property table for the article with its permissions', async () => {
    renderComponent();

    expect(
      await screen.findByTestId('custom-property-table')
    ).toBeInTheDocument();
    expect(mockCustomPropertyTable).toHaveBeenLastCalledWith(
      expect.objectContaining({
        entityType: EntityType.KNOWLEDGE_PAGE,
        entityDetails: expect.objectContaining({ id: 'kp-id-1' }),
        hasEditAccess: true,
        hasPermission: true,
      })
    );
  });

  it('denies viewing and editing custom properties without those permissions', async () => {
    setMockPermissions({
      ViewBasic: true,
      EditAll: false,
      EditCustomFields: false,
      ViewAll: false,
      ViewCustomFields: false,
    });
    renderComponent();

    await screen.findByTestId('custom-property-table');

    expect(mockCustomPropertyTable).toHaveBeenLastCalledWith(
      expect.objectContaining({ hasEditAccess: false, hasPermission: false })
    );
  });

  it('renders full width without the properties panel', async () => {
    const onPageChange = jest.fn();
    renderComponent(onPageChange);
    await screen.findByTestId('custom-property-table');

    expect(onPageChange).toHaveBeenLastCalledWith(
      expect.objectContaining({
        activeTab: EntityTabs.CUSTOM_PROPERTIES,
        rightPanel: null,
      })
    );
  });

  it('keeps the properties panel on the content tab', async () => {
    mockRouteTab = EntityTabs.OVERVIEW;
    const onPageChange = jest.fn();
    renderComponent(onPageChange);
    await screen.findByTestId('block-editor');

    await waitFor(() => {
      expect(onPageChange).toHaveBeenLastCalledWith(
        expect.objectContaining({ rightPanel: expect.anything() })
      );
    });
  });

  it('patches the article extension when a property value is saved', async () => {
    (patchKnowledgePage as jest.Mock).mockResolvedValue({
      ...MOCK_KNOWLEDGE_PAGE,
      extension: { owner: 'data-team' },
      version: 0.2,
    });
    renderComponent();
    await screen.findByTestId('custom-property-table');

    const { entityDetails, onEntityUpdate } =
      mockCustomPropertyTable.mock.calls[
        mockCustomPropertyTable.mock.calls.length - 1
      ][0];
    await act(() =>
      onEntityUpdate({ ...entityDetails, extension: { owner: 'data-team' } })
    );

    expect(patchKnowledgePage).toHaveBeenCalledWith('kp-id-1', [
      { op: 'add', path: '/extension', value: { owner: 'data-team' } },
    ]);
    expect(mockCustomPropertyTable).toHaveBeenLastCalledWith(
      expect.objectContaining({
        entityDetails: expect.objectContaining({
          extension: { owner: 'data-team' },
        }),
      })
    );
  });
});

describe('KnowledgePageDetailComponent tag saves', () => {
  const tier1 = {
    tagFQN: 'Tier.Tier1',
    source: 'Classification',
    labelType: 'Manual',
    state: 'Confirmed',
  };

  beforeEach(() => {
    jest.clearAllMocks();
    setMockPermissions({
      ...ENTITY_PERMISSIONS,
      ViewBasic: true,
      EditAll: true,
    });
    (getKnowledgePageByFqn as jest.Mock).mockImplementation(() =>
      Promise.resolve({ ...MOCK_KNOWLEDGE_PAGE, tags: [tier1] })
    );
  });

  afterEach(() => {
    (getKnowledgePageByFqn as jest.Mock).mockImplementation(() =>
      Promise.resolve(MOCK_KNOWLEDGE_PAGE)
    );
    (patchKnowledgePage as jest.Mock).mockReset();
  });

  it('keeps the article tier when its tags are edited', async () => {
    (patchKnowledgePage as jest.Mock).mockResolvedValue({
      ...MOCK_KNOWLEDGE_PAGE,
      tags: [tier1],
      version: 0.2,
    });
    const onPageChange = jest.fn();
    renderComponent(onPageChange);
    await screen.findByTestId('block-editor');
    await waitFor(() =>
      expect(onPageChange).toHaveBeenLastCalledWith(
        expect.objectContaining({ rightPanel: expect.anything() })
      )
    );

    const { rightPanel } = onPageChange.mock.lastCall[0];
    await act(() =>
      rightPanel.props.children.props.updatePageTag([
        { tagFQN: 'PII.Sensitive', source: 'Classification' },
      ])
    );

    expect(patchKnowledgePage).toHaveBeenCalledWith('kp-id-1', [
      {
        op: 'add',
        path: '/tags/1',
        value: expect.objectContaining({ tagFQN: 'PII.Sensitive' }),
      },
    ]);
  });
});

describe('KnowledgePageDetailComponent body saves', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    setMockPermissions({
      ...ENTITY_PERMISSIONS,
      ViewBasic: true,
      EditAll: true,
    });
  });

  afterEach(() => {
    (getKnowledgePageByFqn as jest.Mock).mockImplementation(() =>
      Promise.resolve(MOCK_KNOWLEDGE_PAGE)
    );
    (patchKnowledgePage as jest.Mock).mockReset();
    (useArticleDraftStore().getDraft as jest.Mock).mockReturnValue(undefined);
  });

  // The save is done when its PATCH lands; the refresh after it must not hold Saving.
  it('ends the save before the extraction refresh returns', async () => {
    (patchKnowledgePage as jest.Mock).mockResolvedValue({
      ...MOCK_KNOWLEDGE_PAGE,
      description: '<p>edited</p>',
      version: 0.2,
    });
    let finishRefresh: ((page: unknown) => void) | undefined;
    (getKnowledgePageByFqn as jest.Mock).mockImplementation(
      (_fqn: string, params?: { fields?: string }) =>
        params?.fields === 'neverExtracted'
          ? new Promise((resolve) => {
              finishRefresh = resolve;
            })
          : Promise.resolve(MOCK_KNOWLEDGE_PAGE)
    );
    const onPageChange = jest.fn();
    renderComponent(onPageChange);
    await screen.findByTestId('title');

    const { onChange } = (BlockEditor as unknown as jest.Mock).mock.calls[
      (BlockEditor as unknown as jest.Mock).mock.calls.length - 1
    ][0];
    act(() => onChange('<p>edited</p>'));
    await act(async () => {
      onPageChange.mock.calls.at(-1)?.[0].handlers.onSave();
    });

    await waitFor(() =>
      expect(getKnowledgePageByFqn).toHaveBeenLastCalledWith('test.page.fqn', {
        fields: 'neverExtracted',
      })
    );

    expect(
      onPageChange.mock.calls.at(-1)?.[0].handlers.contentChangeState
    ).toBe(ContentChangeState.SAVED);

    await act(async () => {
      finishRefresh?.({ ...MOCK_KNOWLEDGE_PAGE, neverExtracted: true });
    });

    expect(onPageChange.mock.calls.at(-1)?.[0].data).toEqual(
      expect.objectContaining({ neverExtracted: true })
    );
  });

  // A draft stashed before the tab closed is saved on load, and that write changes the state too.
  it('refreshes the extraction state after a stashed draft syncs on load', async () => {
    (useArticleDraftStore().getDraft as jest.Mock).mockReturnValue({
      description: '<p>stashed</p>',
      fqn: 'test.page.fqn',
      version: 0.1,
    });
    (patchKnowledgePage as jest.Mock).mockResolvedValue({
      ...MOCK_KNOWLEDGE_PAGE,
      description: '<p>stashed</p>',
      version: 0.2,
    });
    (getKnowledgePageByFqn as jest.Mock).mockImplementation(
      (_fqn: string, params?: { fields?: string }) =>
        Promise.resolve(
          params?.fields === 'neverExtracted'
            ? {
                ...MOCK_KNOWLEDGE_PAGE,
                description: '<p>stashed</p>',
                neverExtracted: true,
                processingStatus: 'Processed',
              }
            : MOCK_KNOWLEDGE_PAGE
        )
    );
    const onPageChange = jest.fn();
    renderComponent(onPageChange);

    await waitFor(() =>
      expect(patchKnowledgePage).toHaveBeenCalledWith('kp-id-1', [
        { op: 'replace', path: '/description', value: '<p>stashed</p>' },
      ])
    );
    await waitFor(() =>
      expect(getKnowledgePageByFqn).toHaveBeenLastCalledWith('test.page.fqn', {
        fields: 'neverExtracted',
      })
    );
    await waitFor(() =>
      expect(onPageChange.mock.calls.at(-1)?.[0].data).toEqual(
        expect.objectContaining({
          description: '<p>stashed</p>',
          neverExtracted: true,
          processingStatus: 'Processed',
        })
      )
    );
  });

  // A PATCH response omits neverExtracted, and a body edit is the write that changes it.
  it('refreshes the extraction state once the body is saved', async () => {
    (patchKnowledgePage as jest.Mock).mockResolvedValue({
      ...MOCK_KNOWLEDGE_PAGE,
      description: '<p>edited</p>',
      version: 0.2,
    });
    (getKnowledgePageByFqn as jest.Mock).mockImplementation(
      (_fqn: string, params?: { fields?: string }) =>
        Promise.resolve(
          params?.fields === 'neverExtracted'
            ? {
                ...MOCK_KNOWLEDGE_PAGE,
                description: '<p>edited</p>',
                neverExtracted: true,
                processingStatus: 'Processed',
              }
            : MOCK_KNOWLEDGE_PAGE
        )
    );
    const onPageChange = jest.fn();
    renderComponent(onPageChange);
    await screen.findByTestId('title');

    const { onChange } = (BlockEditor as unknown as jest.Mock).mock.calls[
      (BlockEditor as unknown as jest.Mock).mock.calls.length - 1
    ][0];
    act(() => onChange('<p>edited</p>'));
    // The Save shortcut flushes the debounced body save instead of waiting it out.
    await act(async () => {
      onPageChange.mock.calls.at(-1)?.[0].handlers.onSave();
    });

    await waitFor(() =>
      expect(getKnowledgePageByFqn).toHaveBeenLastCalledWith('test.page.fqn', {
        fields: 'neverExtracted',
      })
    );
    await waitFor(() =>
      expect(onPageChange.mock.calls.at(-1)?.[0].data).toEqual(
        expect.objectContaining({
          description: '<p>edited</p>',
          neverExtracted: true,
          processingStatus: 'Processed',
        })
      )
    );
  });

  // A page change (here a vote) between keystrokes must not leave an older
  // pending body save to fire after the newer one.
  it('saves only the latest body when the page changes between keystrokes', async () => {
    (patchKnowledgePage as jest.Mock).mockImplementation(
      (_id: string, ops: { value: string }[]) =>
        Promise.resolve({ ...MOCK_KNOWLEDGE_PAGE, description: ops[0].value })
    );
    const onPageChange = jest.fn();
    renderComponent(onPageChange);
    await screen.findByTestId('title');

    act(() => lastProps(BlockEditor).onChange('<p>a</p>'));
    (updateKnowledgePageVote as jest.Mock).mockResolvedValue({
      entity: {
        votes: { upVotes: 1, downVotes: 0, upVoters: [], downVoters: [] },
      },
    });
    await act(async () => {
      onPageChange.mock.calls.at(-1)?.[0].handlers.onVoteChange({
        updatedVoteType: 'votedUp',
      });
    });
    act(() => lastProps(BlockEditor).onChange('<p>ab</p>'));
    await act(async () => {
      onPageChange.mock.calls.at(-1)?.[0].handlers.onSave();
    });
    // Outlast the 3 s body-save delay an orphaned call would fire after.
    await act(async () => {
      jest.advanceTimersByTime(3500);
    });

    expect((patchKnowledgePage as jest.Mock).mock.calls).toEqual([
      [
        'kp-id-1',
        [{ op: 'replace', path: '/description', value: '<p>ab</p>' }],
      ],
    ]);
  });

  // The editor resets to its content prop when they differ, so a save response
  // must not reach it while the user keeps typing.
  it('keeps newer typed text when an older body save returns', async () => {
    let finishSave: ((page: unknown) => void) | undefined;
    (patchKnowledgePage as jest.Mock).mockImplementation(
      () =>
        new Promise((resolve) => {
          finishSave = resolve;
        })
    );
    const onPageChange = jest.fn();
    renderComponent(onPageChange);
    await screen.findByTestId('title');

    act(() => lastProps(BlockEditor).onChange('<p>a</p>'));
    await act(async () => {
      onPageChange.mock.calls.at(-1)?.[0].handlers.onSave();
    });
    act(() => lastProps(BlockEditor).onChange('<p>ab</p>'));
    await act(async () => {
      finishSave?.({
        ...MOCK_KNOWLEDGE_PAGE,
        description: '<p>a</p>',
        version: 0.2,
      });
    });

    expect(lastProps(BlockEditor).content).toBe(
      MOCK_KNOWLEDGE_PAGE.description
    );
  });

  // Undoing back to the saved text while a save is in flight must still be saved.
  it('saves a revert typed while the previous save was in flight', async () => {
    let finishSave: ((page: unknown) => void) | undefined;
    (patchKnowledgePage as jest.Mock).mockImplementation(
      (_id: string, ops: { value: string }[]) =>
        new Promise((resolve) => {
          finishSave = () =>
            resolve({ ...MOCK_KNOWLEDGE_PAGE, description: ops[0].value });
        })
    );
    const onPageChange = jest.fn();
    renderComponent(onPageChange);
    await screen.findByTestId('title');

    act(() => lastProps(BlockEditor).onChange('<p>edited</p>'));
    await act(async () => {
      onPageChange.mock.calls.at(-1)?.[0].handlers.onSave();
    });
    act(() => lastProps(BlockEditor).onChange(MOCK_KNOWLEDGE_PAGE.description));
    await act(async () => {
      finishSave?.(undefined);
    });
    await act(async () => {
      jest.advanceTimersByTime(3500);
    });

    expect((patchKnowledgePage as jest.Mock).mock.calls.at(-1)).toEqual([
      'kp-id-1',
      [
        {
          op: 'replace',
          path: '/description',
          value: MOCK_KNOWLEDGE_PAGE.description,
        },
      ],
    ]);
  });

  // Leaving the Content tab unmounts the editor; it must come back with what was
  // typed, not the text from page load.
  it('restores the typed body when the Content tab is shown again', async () => {
    (patchKnowledgePage as jest.Mock).mockImplementation(
      (_id: string, ops: { value: string }[]) =>
        Promise.resolve({ ...MOCK_KNOWLEDGE_PAGE, description: ops[0].value })
    );
    const onPageChange = jest.fn();
    renderComponent(onPageChange);
    await screen.findByTestId('title');

    act(() => lastProps(BlockEditor).onChange('<p>typed</p>'));
    act(() =>
      onPageChange.mock.calls.at(-1)?.[0].onTabChange(EntityTabs.ACTIVITY_FEED)
    );
    act(() =>
      onPageChange.mock.calls.at(-1)?.[0].onTabChange(EntityTabs.OVERVIEW)
    );

    expect(lastProps(BlockEditor).content).toBe('<p>typed</p>');
  });

  it('sends a pending body save when the page unmounts', async () => {
    (patchKnowledgePage as jest.Mock).mockResolvedValue(MOCK_KNOWLEDGE_PAGE);
    const { unmount } = renderComponent();
    await screen.findByTestId('title');

    act(() => lastProps(BlockEditor).onChange('<p>pending</p>'));
    unmount();

    expect(patchKnowledgePage).toHaveBeenCalledWith('kp-id-1', [
      { op: 'replace', path: '/description', value: '<p>pending</p>' },
    ]);
  });

  // The debouncer is shared across articles, so a pending save must go to the
  // article it was typed in before the next one loads.
  it('sends a pending body save to the previous article on article switch', async () => {
    (patchKnowledgePage as jest.Mock).mockResolvedValue(MOCK_KNOWLEDGE_PAGE);
    const { rerender } = renderComponent();
    await screen.findByTestId('title');

    act(() => lastProps(BlockEditor).onChange('<p>pending</p>'));
    // The next article's permissions are still loading, so its flags are all false.
    const granted = mockUseEntityPermissions.getMockImplementation();
    mockUseEntityPermissions.mockImplementation(
      (resource: unknown, fqn: string, options: unknown) =>
        fqn === 'other.page.fqn'
          ? {
              permissions: {},
              isLoading: false,
              error: null,
              refresh: jest.fn(),
              ...getDerivedPermissionFlags({} as OperationPermission, false),
              hasViewAccess: true,
            }
          : granted?.(resource, fqn, options)
    );
    (getKnowledgePageByFqn as jest.Mock).mockImplementation(() =>
      Promise.resolve({
        ...MOCK_KNOWLEDGE_PAGE,
        id: 'kp-id-2',
        fullyQualifiedName: 'other.page.fqn',
      })
    );
    mockRouteFqn = 'other.page.fqn';
    try {
      rerender(<KnowledgePageDetailComponent onPageChange={jest.fn()} />);
      await screen.findByTestId('title');
      await act(async () => {
        jest.advanceTimersByTime(3500);
      });

      expect(
        (patchKnowledgePage as jest.Mock).mock.calls.filter(
          ([, ops]) => ops[0].path === '/description'
        )
      ).toEqual([
        [
          'kp-id-1',
          [{ op: 'replace', path: '/description', value: '<p>pending</p>' }],
        ],
      ]);
    } finally {
      mockRouteFqn = 'test.page.fqn';
    }
  });
});

describe('KnowledgePageDetailComponent drafts', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    setMockPermissions({
      ...ENTITY_PERMISSIONS,
      ViewBasic: true,
      EditAll: true,
    });
  });

  it('stashes a pending draft on pagehide, which a reload never unmounts', async () => {
    renderComponent();
    await screen.findByTestId('title');

    const { onChange } = (BlockEditor as unknown as jest.Mock).mock.calls[
      (BlockEditor as unknown as jest.Mock).mock.calls.length - 1
    ][0];
    act(() => onChange('<p>edited</p>'));

    const { setDraft } = useArticleDraftStore();

    expect(setDraft).not.toHaveBeenCalled();

    act(() => {
      window.dispatchEvent(new Event('pagehide'));
    });

    expect(setDraft).toHaveBeenCalledWith('kp-id-1', {
      description: '<p>edited</p>',
      fqn: 'test.page.fqn',
      version: 0.1,
    });
  });
});

describe('KnowledgePageDetailComponent extraction requests', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    setMockPermissions({
      ...ENTITY_PERMISSIONS,
      ViewBasic: true,
      EditAll: true,
    });
  });

  afterEach(() => {
    (getKnowledgePageByFqn as jest.Mock).mockImplementation(() =>
      Promise.resolve(MOCK_KNOWLEDGE_PAGE)
    );
  });

  // The right panel is handed to the layout; render it to reach the callback it is given.
  const openRightPanel = async (onPageChange: jest.Mock) => {
    await waitFor(() =>
      expect(onPageChange.mock.calls.at(-1)?.[0].rightPanel).toBeTruthy()
    );
    render(onPageChange.mock.calls.at(-1)?.[0].rightPanel, {
      wrapper: MemoryRouter,
    });

    return (KnowledgePageDetailRightPanel as jest.Mock).mock.calls.at(-1)?.[0]
      .onExtractionStateChange;
  };

  it('shows the state an extraction request leaves the article in', async () => {
    const onPageChange = jest.fn();
    renderComponent(onPageChange);
    await screen.findByTestId('title');
    const onExtractionStateChange = await openRightPanel(onPageChange);

    act(() =>
      onExtractionStateChange({
        ...MOCK_KNOWLEDGE_PAGE,
        neverExtracted: false,
        processingStatus: 'Queued',
      })
    );

    expect(onPageChange.mock.calls.at(-1)?.[0].data).toEqual(
      expect.objectContaining({
        description: 'test description',
        neverExtracted: false,
        processingStatus: 'Queued',
      })
    );
  });

  // A refresh a body save started earlier read the article before the request queued it.
  it('keeps that state over an older refresh that returns after it', async () => {
    (patchKnowledgePage as jest.Mock).mockResolvedValue({
      ...MOCK_KNOWLEDGE_PAGE,
      description: '<p>edited</p>',
      version: 0.2,
    });
    let finishRefresh: ((page: unknown) => void) | undefined;
    (getKnowledgePageByFqn as jest.Mock).mockImplementation(
      (_fqn: string, params?: { fields?: string }) =>
        params?.fields === 'neverExtracted'
          ? new Promise((resolve) => {
              finishRefresh = resolve;
            })
          : Promise.resolve(MOCK_KNOWLEDGE_PAGE)
    );
    const onPageChange = jest.fn();
    renderComponent(onPageChange);
    await screen.findByTestId('title');
    const onExtractionStateChange = await openRightPanel(onPageChange);

    const { onChange } = (BlockEditor as unknown as jest.Mock).mock.calls[
      (BlockEditor as unknown as jest.Mock).mock.calls.length - 1
    ][0];
    act(() => onChange('<p>edited</p>'));
    await act(async () => {
      onPageChange.mock.calls.at(-1)?.[0].handlers.onSave();
    });
    await waitFor(() => expect(finishRefresh).toBeDefined());

    act(() =>
      onExtractionStateChange({
        ...MOCK_KNOWLEDGE_PAGE,
        neverExtracted: false,
        processingStatus: 'Queued',
      })
    );
    await act(async () => {
      finishRefresh?.({ ...MOCK_KNOWLEDGE_PAGE, neverExtracted: true });
    });

    expect(onPageChange.mock.calls.at(-1)?.[0].data).toEqual(
      expect.objectContaining({
        neverExtracted: false,
        processingStatus: 'Queued',
      })
    );
  });
});
