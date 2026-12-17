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

import { act, fireEvent, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, useNavigate } from 'react-router-dom';
import { ActivityEvent } from '../../../generated/entity/activity/activityEvent';
import {
  Conversation,
  ConversationSource,
} from '../../../generated/entity/feed/conversation';
import {
  createConversation,
  listConversations,
} from '../../../rest/conversationsAPI';
import { renderWithQueryClient } from '../../../test/unit/test-utils';
import ConversationDrawer from './ConversationDrawer';

const COLUMN_LINK =
  '<#E::table::service.database.schema.orders::columns::id::description>';

const conversation: Conversation = {
  about: COLUMN_LINK,
  createdAt: 1,
  createdBy: { id: 'user-1', type: 'user', name: 'admin' },
  entityRef: { id: 'table-1', type: 'table', name: 'table' },
  id: 'conversation-1',
  message: 'Root message',
  replyCount: 0,
  resolved: false,
  source: ConversationSource.User,
  updatedAt: 1,
};

let isObserverInView = false;

jest.mock('../../../rest/conversationsAPI', () => ({
  createConversation: jest.fn(),
  listConversations: jest.fn(),
}));

jest.mock('../../../hooks/useElementInView', () => ({
  useElementInView: () => [{ current: null }, isObserverInView],
}));

jest.mock('../../common/CommentComposer/CommentComposer', () =>
  jest.fn(({ onSave }) => (
    <button data-testid="conversation-editor" onClick={() => onSave('Hello')}>
      Editor
    </button>
  ))
);

jest.mock('../../ActivityFeed/ActivityFeedPanel/FeedPanelBodyV1New', () =>
  jest.fn(({ feed, onFeedClick }) => (
    <button
      data-testid={`conversation-${feed.id}`}
      onClick={() => onFeedClick(feed)}>
      {feed.message}
    </button>
  ))
);

jest.mock('../../ActivityFeed/ActivityFeedPanel/FeedItemDetail', () =>
  jest.fn(({ feed, activity }) => (
    <p data-testid="feed-item-detail">{feed?.id ?? activity?.id}</p>
  ))
);

jest.mock('../../ActivityFeed/Shared/FeedFieldPath/FeedFieldPath', () =>
  jest.fn(({ about, entityType }) => (
    <span data-testid="drawer-field-path">{`${entityType}|${about}`}</span>
  ))
);

const renderDrawer = (ui: JSX.Element) =>
  renderWithQueryClient(<MemoryRouter>{ui}</MemoryRouter>);

describe('ConversationDrawer', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    isObserverInView = false;
    (listConversations as jest.Mock).mockResolvedValue({
      data: [conversation],
      paging: {},
    });
  });

  it('opens on one conversation in the floating drawer, titled Conversation, with no tabs', async () => {
    renderDrawer(
      <ConversationDrawer
        open
        conversation={conversation}
        onClose={jest.fn()}
      />
    );

    expect(await screen.findByTestId('header-title')).toHaveTextContent(
      'label.conversation'
    );
    expect(screen.getByRole('dialog')).toHaveAttribute(
      'data-variant',
      'floating'
    );
    expect(screen.getByTestId('feed-item-detail')).toHaveTextContent(
      conversation.id
    );
    expect(
      screen.getByTestId('conversation-drawer-subtitle')
    ).toHaveTextContent(/^orders/);
    expect(screen.getByTestId('drawer-field-path')).toHaveTextContent(
      `table|${COLUMN_LINK}`
    );
    expect(screen.queryByRole('tablist')).not.toBeInTheDocument();
    expect(
      screen.queryByTestId('add-new-conversation')
    ).not.toBeInTheDocument();
    expect(screen.queryByTestId('thread-back')).not.toBeInTheDocument();
    expect(listConversations).not.toHaveBeenCalled();
  });

  it('opens on one activity', async () => {
    const activity = { id: 'activity-1', about: COLUMN_LINK } as ActivityEvent;

    renderDrawer(
      <ConversationDrawer open activity={activity} onClose={jest.fn()} />
    );

    expect(await screen.findByTestId('feed-item-detail')).toHaveTextContent(
      'activity-1'
    );
  });

  // No outer ActivityFeedProvider here, as on the data product page.
  it('lists the conversations on a field link, opens one and goes back', async () => {
    renderDrawer(
      <ConversationDrawer open threadLink={COLUMN_LINK} onClose={jest.fn()} />
    );

    await waitFor(() =>
      expect(listConversations).toHaveBeenCalledWith({
        after: undefined,
        entityLink: COLUMN_LINK,
      })
    );

    expect(screen.getByTestId('drawer-field-path')).toHaveTextContent(
      `table|${COLUMN_LINK}`
    );
    expect(screen.getByTestId('observer-element')).toBeInTheDocument();

    fireEvent.click(await screen.findByTestId('conversation-conversation-1'));

    expect(await screen.findByTestId('feed-item-detail')).toHaveTextContent(
      conversation.id
    );
    expect(
      screen.queryByTestId('add-new-conversation')
    ).not.toBeInTheDocument();

    fireEvent.click(screen.getByTestId('thread-back'));

    expect(
      await screen.findByTestId('conversation-conversation-1')
    ).toBeInTheDocument();
    expect(screen.queryByTestId('feed-item-detail')).not.toBeInTheDocument();
  });

  it('starts a new conversation from the header action', async () => {
    (createConversation as jest.Mock).mockResolvedValue({
      ...conversation,
      id: 'conversation-2',
      message: 'Hello',
    });

    renderDrawer(
      <ConversationDrawer open threadLink={COLUMN_LINK} onClose={jest.fn()} />
    );

    await screen.findByTestId('conversation-conversation-1');

    expect(screen.queryByTestId('conversation-editor')).not.toBeInTheDocument();

    expect(screen.getByTestId('add-new-conversation')).toHaveTextContent(
      'label.create'
    );

    fireEvent.click(screen.getByTestId('add-new-conversation'));
    fireEvent.click(await screen.findByTestId('conversation-editor'));

    await waitFor(() =>
      expect(createConversation).toHaveBeenCalledWith({
        about: COLUMN_LINK,
        message: 'Hello',
      })
    );

    expect(
      await screen.findByTestId('conversation-conversation-2')
    ).toBeInTheDocument();
    expect(screen.queryByTestId('conversation-editor')).not.toBeInTheDocument();
  });

  it('opens the composer straight away when the field has no conversations', async () => {
    (listConversations as jest.Mock).mockResolvedValue({
      data: [],
      paging: {},
    });

    renderDrawer(
      <ConversationDrawer open threadLink={COLUMN_LINK} onClose={jest.fn()} />
    );

    expect(
      await screen.findByTestId('conversation-editor')
    ).toBeInTheDocument();
    expect(
      screen.queryByTestId('add-new-conversation')
    ).not.toBeInTheDocument();
  });

  it('loads the next page with the keyset cursor', async () => {
    (listConversations as jest.Mock)
      .mockResolvedValueOnce({
        data: [conversation],
        paging: { after: 'next-cursor' },
      })
      .mockResolvedValueOnce({
        data: [{ ...conversation, id: 'conversation-2' }],
        paging: {},
      });

    const { rerender } = renderDrawer(
      <ConversationDrawer open threadLink={COLUMN_LINK} onClose={jest.fn()} />
    );
    await screen.findByTestId('conversation-conversation-1');

    isObserverInView = true;
    rerender(
      <MemoryRouter>
        <ConversationDrawer open threadLink={COLUMN_LINK} onClose={jest.fn()} />
      </MemoryRouter>
    );

    await waitFor(() =>
      expect(listConversations).toHaveBeenLastCalledWith({
        after: 'next-cursor',
        entityLink: COLUMN_LINK,
      })
    );

    expect(
      await screen.findByTestId('conversation-conversation-2')
    ).toBeInTheDocument();
  });

  it('closes from the header close button and from Escape', async () => {
    const onClose = jest.fn();

    renderDrawer(
      <ConversationDrawer open conversation={conversation} onClose={onClose} />
    );

    fireEvent.click(await screen.findByTestId('closeDrawer'));

    expect(onClose).toHaveBeenCalledTimes(1);

    act(() => {
      fireEvent.keyDown(screen.getByRole('dialog'), { key: 'Escape' });
    });

    expect(onClose).toHaveBeenCalledTimes(2);
  });

  it('closes once the app navigates away', async () => {
    const onClose = jest.fn();
    const NavigateButton = () => {
      const navigate = useNavigate();

      return (
        <button data-testid="navigate" onClick={() => navigate('/glossary')}>
          Go
        </button>
      );
    };

    renderDrawer(
      <>
        <NavigateButton />
        <ConversationDrawer
          open
          conversation={conversation}
          onClose={onClose}
        />
      </>
    );

    await screen.findByTestId('feed-item-detail');

    expect(onClose).not.toHaveBeenCalled();

    fireEvent.click(screen.getByTestId('navigate'));

    expect(onClose).toHaveBeenCalledTimes(1);
  });
});
