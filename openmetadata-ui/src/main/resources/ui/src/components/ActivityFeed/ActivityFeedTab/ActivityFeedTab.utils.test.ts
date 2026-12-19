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
import { ActivityEvent } from '../../../generated/entity/activity/activityEvent';
import { Conversation } from '../../../generated/entity/feed/conversation';
import {
  cutMergedFeed,
  getConversationTimestamp,
} from './ActivityFeedTab.utils';

const events = (...timestamps: number[]) =>
  timestamps.map((timestamp) => ({
    id: `e${timestamp}`,
    timestamp,
  })) as ActivityEvent[];

const conversations = (...timestamps: number[]) =>
  timestamps.map((updatedAt) => ({
    id: `c${updatedAt}`,
    updatedAt,
  })) as Conversation[];

describe('cutMergedFeed', () => {
  it('shows both lists whole when neither has more', () => {
    const result = cutMergedFeed(
      { items: events(50, 10), hasMore: false },
      { items: conversations(40, 5), hasMore: false }
    );

    expect(result.activity).toHaveLength(2);
    expect(result.conversations).toHaveLength(2);
  });

  it('stops both lists at the oldest event when only the activity has more', () => {
    const result = cutMergedFeed(
      { items: events(50, 30), hasMore: true },
      { items: conversations(40, 20), hasMore: false }
    );

    expect(result.activity.map((event) => event.timestamp)).toEqual([50, 30]);
    expect(result.conversations.map((feed) => feed.updatedAt)).toEqual([40]);
  });

  it('stops at the newer of the two points when both lists have more', () => {
    const result = cutMergedFeed(
      { items: events(50, 30), hasMore: true },
      { items: conversations(45, 35), hasMore: true }
    );

    expect(result.activity.map((event) => event.timestamp)).toEqual([50]);
    expect(result.conversations.map((feed) => feed.updatedAt)).toEqual([
      45, 35,
    ]);
  });

  it('extends only the list that sets the cut', () => {
    const result = cutMergedFeed(
      { items: events(50, 10), hasMore: true },
      { items: conversations(45, 35), hasMore: true }
    );

    expect(result.extendsActivity).toBe(false);
    expect(result.extendsConversations).toBe(true);
  });

  it('extends a list that has more but no rows yet', () => {
    const result = cutMergedFeed(
      { items: [], hasMore: true },
      { items: conversations(45, 35), hasMore: true }
    );

    expect(result.extendsActivity).toBe(true);
    expect(result.extendsConversations).toBe(true);
  });

  it('extends neither list once both are whole', () => {
    const result = cutMergedFeed(
      { items: events(50), hasMore: false },
      { items: conversations(45), hasMore: false }
    );

    expect(result.extendsActivity).toBe(false);
    expect(result.extendsConversations).toBe(false);
  });
});

describe('getConversationTimestamp', () => {
  it('uses the update time, falling back to the creation time', () => {
    expect(
      getConversationTimestamp({ updatedAt: 2, createdAt: 1 } as Conversation)
    ).toBe(2);
    expect(getConversationTimestamp({ createdAt: 1 } as Conversation)).toBe(1);
  });
});
