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
import { ActivityEvent } from '../../../generated/entity/activity/activityEvent';
import { Conversation } from '../../../generated/entity/feed/conversation';
import ActivityFeedCardNew from '../ActivityFeedCardNew/ActivityFeedcardNew.component';
import FeedItemDetail from './FeedItemDetail';

jest.mock('../ActivityFeedCardNew/ActivityFeedcardNew.component', () =>
  jest.fn(() => <div data-testid="feed-card" />)
);

describe('FeedItemDetail', () => {
  it('frames an open conversation with its thread and reply box', () => {
    const feed = { id: 'conversation-1' } as Conversation;

    render(<FeedItemDetail className="tw:mx-4" feed={feed} />);

    expect(screen.getByTestId('message-container')).toHaveClass('tw:mx-4');
    expect(ActivityFeedCardNew).toHaveBeenCalledWith(
      {
        feed,
        isForFeedTab: true,
        isOpenInDrawer: true,
        isThreadPanel: true,
        showThread: true,
      },
      expect.anything()
    );
  });

  it('shows an open activity unframed, with its thread', () => {
    const activity = { id: 'activity-1' } as ActivityEvent;

    render(<FeedItemDetail activity={activity} />);

    expect(screen.queryByTestId('message-container')).not.toBeInTheDocument();
    expect(ActivityFeedCardNew).toHaveBeenLastCalledWith(
      {
        activity,
        isForFeedTab: true,
        isOpenInDrawer: true,
        showThread: true,
      },
      expect.anything()
    );
  });
});
