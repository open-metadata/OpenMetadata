/*
 *  Copyright 2025 Collate.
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
import { getEntityActivityByFqn } from '../rest/activityAPI';
import { listConversations } from '../rest/conversationsAPI';
import { fetchEntityActivityCounts, getFeedTotalCount } from './FeedUtilsPure';

jest.mock('../rest/activityAPI', () => ({
  getEntityActivityByFqn: jest.fn(),
}));

jest.mock('../rest/conversationsAPI', () => ({
  listConversations: jest.fn(),
}));

jest.mock('../rest/tasksAPI', () => ({
  getTaskCounts: jest.fn(),
}));

describe('getFeedTotalCount', () => {
  it('sums conversations, activity and open tasks only', () => {
    expect(
      getFeedTotalCount({
        conversationCount: 1,
        activityCount: 2,
        openTaskCount: 2,
      })
    ).toBe(5);
  });

  it('returns zero when every visible count is zero', () => {
    expect(
      getFeedTotalCount({
        conversationCount: 0,
        activityCount: 0,
        openTaskCount: 0,
      })
    ).toBe(0);
  });
});

describe('fetchEntityActivityCounts', () => {
  it('counts the conversations on the entity fields too', async () => {
    (listConversations as jest.Mock).mockResolvedValue({
      data: [],
      paging: { total: 1 },
    });
    (getEntityActivityByFqn as jest.Mock).mockResolvedValue({
      data: [],
      paging: { total: 0 },
    });

    await expect(
      fetchEntityActivityCounts('pipeline', 'svc.p')
    ).resolves.toEqual({ activityCount: 0, conversationCount: 1 });
    expect(listConversations).toHaveBeenCalledWith({
      entityLink: '<#E::pipeline::svc.p>',
      includeFields: true,
      limit: 1,
    });
  });
});
