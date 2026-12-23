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
import { act, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { EntityTabs } from '../../../enums/entity.enum';
import {
  patchKnowledgePage,
  updateKnowledgePageVote,
} from '../../../rest/knowledgeCenterAPI';
import BlockEditor from '../../BlockEditor/BlockEditor';
import KnowledgePageDetailComponent from './KnowledgePageDetailComponent';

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

jest.mock('../../../utils/useRequiredParams', () => ({
  useRequiredParams: () => ({ fqn: 'test.page.fqn' }),
}));

jest.mock('../../../context/PermissionProvider/PermissionProvider', () => ({
  usePermissionProvider: jest.fn().mockReturnValue({
    getEntityPermissionByFqn: jest.fn().mockResolvedValue({
      ViewAll: true,
      ViewBasic: true,
      EditAll: true,
      EditDescription: true,
      EditDisplayName: true,
    }),
  }),
}));

jest.mock(
  '../../ActivityFeed/ActivityFeedProvider/ActivityFeedProvider',
  () => ({
    useActivityFeedProvider: jest.fn().mockReturnValue({
      postFeed: jest.fn(),
      deleteFeed: jest.fn(),
      updateFeed: jest.fn(),
    }),
  })
);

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

// mockImplementation keeps MOCK_KNOWLEDGE_PAGE lazy: jest.mock is hoisted above it.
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

jest.mock('../../../utils/FeedUtilsPure', () => ({
  fetchEntityTaskCountsInto: jest.fn(),
  fetchEntityActivityCountInto: jest.fn(),
  getFeedCounts: jest.fn(),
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

jest.mock('../TitleComponent/TitleComponent', () => ({
  TitleComponent: jest
    .fn()
    .mockImplementation(() => <div data-testid="title" />),
}));

jest.mock('../../BlockEditor/BlockEditor', () => ({
  __esModule: true,
  default: jest
    .fn()
    .mockImplementation(() => <div data-testid="block-editor" />),
}));

const lastProps = (component: unknown) =>
  (component as jest.Mock).mock.calls.at(-1)[0];

const renderComponent = (onPageChange = jest.fn()) =>
  render(<KnowledgePageDetailComponent onPageChange={onPageChange} />, {
    wrapper: MemoryRouter,
  });

const echoPatch = (_id: string, ops: { value: string }[]) =>
  Promise.resolve({ ...MOCK_KNOWLEDGE_PAGE, description: ops[0].value });

describe('KnowledgePageDetailComponent body saves', () => {
  beforeEach(() => {
    jest.clearAllMocks();
  });

  afterEach(() => {
    (patchKnowledgePage as jest.Mock).mockReset();
  });

  // A page change (here a vote) between keystrokes must not leave an older
  // pending body save to fire after the newer one.
  it('saves only the latest body when the page changes between keystrokes', async () => {
    (patchKnowledgePage as jest.Mock).mockImplementation(echoPatch);
    (updateKnowledgePageVote as jest.Mock).mockResolvedValue({
      entity: {
        votes: { upVotes: 1, downVotes: 0, upVoters: [], downVoters: [] },
      },
    });
    const onPageChange = jest.fn();
    renderComponent(onPageChange);
    await screen.findByTestId('title');

    act(() => lastProps(BlockEditor).onChange('<p>a</p>'));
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
    let finishSave: (() => void) | undefined;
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
      finishSave?.();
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
    (patchKnowledgePage as jest.Mock).mockImplementation(echoPatch);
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
});
