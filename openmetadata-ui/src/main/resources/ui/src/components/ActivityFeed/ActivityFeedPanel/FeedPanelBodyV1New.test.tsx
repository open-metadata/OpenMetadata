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
import { fireEvent, render, screen } from '@testing-library/react';
import {
  ActivityEvent,
  ActivityEventType,
} from '../../../generated/entity/activity/activityEvent';
import {
  Conversation,
  ConversationSource,
} from '../../../generated/entity/feed/conversation';
import ActivityFeedCardNew from '../ActivityFeedCardNew/ActivityFeedcardNew.component';
import ActivityFeedListV1New from '../ActivityFeedList/ActivityFeedListV1New.component';
import FeedPanelBodyV1New from './FeedPanelBodyV1New';

jest.mock('../ActivityFeedCardNew/ActivityFeedcardNew.component', () =>
  jest.fn(({ onReplyPress }) => (
    <div data-testid="card-content">
      <button data-testid="reply" onClick={onReplyPress}>
        Reply
      </button>
    </div>
  ))
);

const conversation: Conversation = {
  about: '<#E::table::service.table>',
  createdAt: 1,
  createdBy: { id: 'author-id', type: 'user', name: 'alice' },
  entityRef: { id: 'table-id', type: 'table', name: 'table' },
  id: 'conversation-1',
  message: 'Root',
  replyCount: 0,
  resolved: false,
  source: ConversationSource.User,
  updatedAt: 1,
};

const activity: ActivityEvent = {
  entity: { id: 'table-id', type: 'table', name: 'table' },
  eventType: ActivityEventType.DescriptionUpdated,
  id: 'activity-1',
  summary: 'Description updated',
  timestamp: 1,
};

describe('FeedPanelBodyV1New', () => {
  it.each([
    ['a conversation', { feed: conversation }],
    ['an activity', { activity }],
  ])(
    'renders a plain card, not a focusable button, for %s nobody handles a press on',
    (_, props) => {
      render(<FeedPanelBodyV1New {...props} />);

      const card = screen.getByTestId('message-container');

      expect(card).not.toHaveAttribute('role');
      expect(card).not.toHaveAttribute('tabindex');
    }
  );

  it('opens the conversation from a click anywhere on the card', () => {
    const onFeedClick = jest.fn();
    render(
      <FeedPanelBodyV1New feed={conversation} onFeedClick={onFeedClick} />
    );

    expect(screen.getByTestId('message-container')).toHaveAttribute(
      'role',
      'button'
    );

    fireEvent.click(screen.getByTestId('card-content'));

    expect(onFeedClick).toHaveBeenCalledWith(conversation);
  });

  it('opens the activity from a click or Enter/Space on the card', () => {
    const onActivityClick = jest.fn();
    render(
      <FeedPanelBodyV1New
        activity={activity}
        onActivityClick={onActivityClick}
      />
    );
    const card = screen.getByTestId('message-container');

    expect(card).toHaveAttribute('role', 'button');
    expect(card).toHaveAttribute('tabindex', '0');

    fireEvent.click(screen.getByTestId('card-content'));
    fireEvent.keyDown(card, { key: 'Enter' });
    fireEvent.keyDown(card, { key: ' ' });

    expect(onActivityClick).toHaveBeenCalledTimes(3);
    expect(onActivityClick).toHaveBeenCalledWith(activity);
  });

  it('opens the conversation only from Reply in the thread panel', () => {
    const onFeedClick = jest.fn();
    render(
      <FeedPanelBodyV1New
        isThreadPanel
        feed={conversation}
        onFeedClick={onFeedClick}
      />
    );

    expect(screen.getByTestId('message-container')).not.toHaveAttribute('role');

    fireEvent.click(screen.getByTestId('card-content'));

    expect(onFeedClick).not.toHaveBeenCalled();

    fireEvent.click(screen.getByTestId('reply'));

    expect(onFeedClick).toHaveBeenCalledWith(conversation);
  });

  it.each([
    ['a conversation', { feed: conversation }],
    ['an activity', { activity }],
  ])('does not open %s again while it is open', (_, props) => {
    const onFeedClick = jest.fn();
    const onActivityClick = jest.fn();
    render(
      <FeedPanelBodyV1New
        isActive
        {...props}
        onActivityClick={onActivityClick}
        onFeedClick={onFeedClick}
      />
    );

    fireEvent.click(screen.getByTestId('message-container'));

    expect(onFeedClick).not.toHaveBeenCalled();
    expect(onActivityClick).not.toHaveBeenCalled();
  });

  it('re-renders only the cards whose selection changed when another card is selected', () => {
    const second: Conversation = {
      ...conversation,
      id: 'conversation-2',
      updatedAt: 2,
    };
    const listProps = {
      activityList: [activity],
      emptyPlaceholderText: '',
      feedList: [conversation, second],
      isLoading: false,
      onActivityClick: jest.fn(),
      onFeedClick: jest.fn(),
    };
    const { rerender } = render(
      <ActivityFeedListV1New
        {...listProps}
        activeFeedId={conversation.id}
        selectedThread={conversation}
      />
    );
    (ActivityFeedCardNew as jest.Mock).mockClear();

    rerender(
      <ActivityFeedListV1New
        {...listProps}
        activeFeedId={second.id}
        selectedThread={second}
      />
    );

    const renderedIds = (ActivityFeedCardNew as jest.Mock).mock.calls.map(
      ([props]) => props.feed?.id ?? props.activity?.id
    );

    expect(renderedIds.sort()).toEqual([conversation.id, second.id]);
  });
});
