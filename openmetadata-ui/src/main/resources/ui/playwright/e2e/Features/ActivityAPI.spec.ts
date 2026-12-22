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
import { expect } from '@playwright/test';
import { DOMAIN_TAGS } from '../../constant/config';
import { TableClass } from '../../support/entity/TableClass';
import {
  getFeedItemByText,
  insertActivityEventForTest,
  THUMBS_UP_EMOJI,
  toggleThumbsUpReaction,
  visitTableActivityFeed,
} from '../../utils/activityAPI';
import {
  clickFeedReaction,
  postActivityComment,
} from '../../utils/activityFeed';
import { createAdminApiContext } from '../../utils/admin';
import { getApiContext, redirectToHomePage, uuid } from '../../utils/common';
import { waitForAllLoadersToDisappear } from '../../utils/entity';
import { test } from '../fixtures/pages';

test.describe(
  'Activity API - Reactions',
  { tag: [DOMAIN_TAGS.DISCOVERY] },
  () => {
    let reactionsTable: TableClass;
    let addReactionFeedText: string;
    let removeReactionFeedText: string;

    test.beforeAll('Setup: create table and feed items', async () => {
      const { apiContext, afterAction } = await createAdminApiContext();

      reactionsTable = new TableClass();
      addReactionFeedText = `Test activity for adding reaction ${uuid()}`;
      removeReactionFeedText = `Test activity for removing reaction ${uuid()}`;

      try {
        await reactionsTable.create(apiContext);
        await insertActivityEventForTest(
          apiContext,
          reactionsTable,
          addReactionFeedText
        );
        await insertActivityEventForTest(
          apiContext,
          reactionsTable,
          removeReactionFeedText
        );
      } finally {
        await afterAction();
      }
    });

    test.beforeEach(async ({ page }) => {
      await redirectToHomePage(page);
      await waitForAllLoadersToDisappear(page);
    });

    test('adds a reaction to a feed item', async ({ page }) => {
      await test.step('Open the activity feed', async () => {
        await visitTableActivityFeed(page, reactionsTable);
      });

      await test.step('Add thumbs-up reaction and verify it is visible', async () => {
        const feedItem = await getFeedItemByText(page, addReactionFeedText);

        await toggleThumbsUpReaction(feedItem, page);
        await expect(
          feedItem.getByRole('button', { name: new RegExp(THUMBS_UP_EMOJI) })
        ).toBeVisible({ timeout: 5_000 });
      });
    });

    test('removes an existing reaction from a feed item', async ({ page }) => {
      await test.step('Open the activity feed', async () => {
        await visitTableActivityFeed(page, reactionsTable);
      });

      await test.step('Add and then remove thumbs-up reaction', async () => {
        const feedItem = await getFeedItemByText(page, removeReactionFeedText);

        await toggleThumbsUpReaction(feedItem, page);
        await expect(
          feedItem.getByRole('button', { name: new RegExp(THUMBS_UP_EMOJI) })
        ).toBeVisible({ timeout: 5_000 });

        await toggleThumbsUpReaction(feedItem, page);
        await expect(
          feedItem.getByRole('button', { name: new RegExp(THUMBS_UP_EMOJI) })
        ).not.toBeVisible({ timeout: 5_000 });
      });
    });
  }
);

test.describe(
  'Activity API - Comments',
  { tag: [DOMAIN_TAGS.DISCOVERY] },
  () => {
    let commentsTable: TableClass;
    let commentFeedText: string;
    let adminDisplayName: string;

    test.beforeAll('Setup: create table and feed items', async () => {
      const { apiContext, afterAction } = await createAdminApiContext();

      commentsTable = new TableClass();
      commentFeedText = `Test activity for comments ${uuid()}`;

      try {
        await commentsTable.create(apiContext);
        await insertActivityEventForTest(
          apiContext,
          commentsTable,
          commentFeedText
        );
        const userResponse = await apiContext.get('/api/v1/users/loggedInUser');
        const adminUser = await userResponse.json();
        adminDisplayName = adminUser.displayName ?? adminUser.name;
      } finally {
        await afterAction();
      }
    });

    test.beforeEach(async ({ page }) => {
      await redirectToHomePage(page);
      await waitForAllLoadersToDisappear(page);
    });

    test('adds a comment to a feed item', async ({ page }) => {
      const commentText = `Test comment ${uuid()}`;

      await test.step('Open the activity feed', async () => {
        await visitTableActivityFeed(page, commentsTable);
      });

      await test.step('Open the feed detail and post a comment', async () => {
        const feedItem = await getFeedItemByText(page, commentFeedText);

        await feedItem.click();
        await waitForAllLoadersToDisappear(page);
        await postActivityComment(page, commentText);
      });
    });

    test('creates exactly one reply and isolates activities with the same about', async ({
      page,
    }) => {
      const firstActivityText = `First isolated activity ${uuid()}`;
      const secondActivityText = `Second isolated activity ${uuid()}`;
      const firstReply = `First activity reply ${uuid()}`;
      const subsequentReply = `Subsequent activity reply ${uuid()}`;
      const editedFirstReply = `Edited activity reply ${uuid()}`;
      let firstActivityId = '';
      let secondActivityId = '';

      await test.step('Seed two activities for the same entity', async () => {
        const { apiContext, afterAction } = await getApiContext(page);

        try {
          firstActivityId = await insertActivityEventForTest(
            apiContext,
            commentsTable,
            firstActivityText
          );
          secondActivityId = await insertActivityEventForTest(
            apiContext,
            commentsTable,
            secondActivityText
          );
        } finally {
          await afterAction();
        }
      });

      await test.step('Post first and subsequent replies through the activity route', async () => {
        const activityReplyRequests: string[] = [];
        const conversationCreateRequests: string[] = [];

        page.on('request', (request) => {
          if (request.method() !== 'POST') {
            return;
          }
          if (
            request
              .url()
              .includes(`/api/v1/activity/${firstActivityId}/replies`)
          ) {
            activityReplyRequests.push(request.url());
          }
          if (/\/api\/v1\/conversations(?:\?|$)/.test(request.url())) {
            conversationCreateRequests.push(request.url());
          }
        });

        await visitTableActivityFeed(page, commentsTable);
        const firstActivity = await getFeedItemByText(page, firstActivityText);
        await firstActivity.click();
        await waitForAllLoadersToDisappear(page);

        await postActivityComment(page, firstReply);
        await expect(
          page.getByTestId('feed-reply-card').filter({ hasText: firstReply })
        ).toHaveCount(1);
        expect(activityReplyRequests).toHaveLength(1);
        expect(conversationCreateRequests).toHaveLength(0);

        await postActivityComment(page, subsequentReply);
        await expect(
          page
            .getByTestId('feed-reply-card')
            .filter({ hasText: subsequentReply })
        ).toHaveCount(1);
        expect(activityReplyRequests).toHaveLength(2);
        expect(conversationCreateRequests).toHaveLength(0);
      });

      await test.step('Edit, react to, and delete an activity reply', async () => {
        const firstReplyCard = page
          .getByTestId('feed-reply-card')
          .filter({ hasText: firstReply });
        await firstReplyCard.getByTestId('conversation-actions').click();
        await page.getByRole('menuitem', { name: 'Edit' }).click();

        const editingReplyCard = page
          .getByTestId('feed-reply-card')
          .filter({ has: page.getByTestId('edit-message-editor') });
        const replyEditor = editingReplyCard.locator(
          '[data-testid="editor-wrapper"] [contenteditable="true"]'
        );
        await replyEditor.fill(editedFirstReply);
        const editResponse = page.waitForResponse(
          (response) =>
            response
              .url()
              .includes(`/api/v1/conversations/${firstActivityId}/replies/`) &&
            response.request().method() === 'PATCH'
        );
        await editingReplyCard.getByTestId('send-button').click();
        await editResponse;

        const editedReplyCard = page
          .getByTestId('feed-reply-card')
          .filter({ hasText: editedFirstReply });
        await expect(editedReplyCard).toHaveCount(1);
        await editedReplyCard.getByTestId('add-reactions').click();
        const reactionResponse = page.waitForResponse(
          (response) =>
            response
              .url()
              .includes(`/api/v1/conversations/${firstActivityId}/replies/`) &&
            response.url().endsWith('/reaction/rocket') &&
            response.request().method() === 'PUT'
        );
        await clickFeedReaction(page, 'rocket');
        await reactionResponse;

        await editedReplyCard.getByTestId('emoji-button').hover();
        await expect(
          page
            .getByTestId('popover-content')
            .filter({ hasText: adminDisplayName, visible: true })
        ).toContainText(adminDisplayName);

        await editedReplyCard.getByTestId('conversation-actions').click();
        await page.getByRole('menuitem', { name: 'Delete' }).click();
        const deleteResponse = page.waitForResponse(
          (response) =>
            response
              .url()
              .includes(`/api/v1/conversations/${firstActivityId}/replies/`) &&
            response.request().method() === 'DELETE'
        );
        // The reply delete confirm is ConfirmationModal, which is a core
        // Dialog — scope by its own test id rather than `.ant-modal`.
        await page
          .getByTestId('confirmation-modal')
          .getByTestId('save-button')
          .click();
        await deleteResponse;

        await expect(editedReplyCard).toHaveCount(0);
        await expect(
          page
            .getByTestId('feed-reply-card')
            .filter({ hasText: subsequentReply })
        ).toHaveCount(1);
      });

      await test.step('Verify the second activity has an independent reply container', async () => {
        const { apiContext, afterAction } = await getApiContext(page);

        try {
          const firstResponse = await apiContext.get(
            `/api/v1/activity/${firstActivityId}/replies`
          );
          const secondResponse = await apiContext.get(
            `/api/v1/activity/${secondActivityId}/replies`
          );
          const firstPayload = await firstResponse.json();
          const secondPayload = await secondResponse.json();

          expect(firstResponse.ok()).toBeTruthy();
          expect(secondResponse.ok()).toBeTruthy();
          expect(firstPayload.data).toHaveLength(1);
          expect(firstPayload.data[0].message.replace(/\s+/g, ' ')).toBe(
            subsequentReply
          );
          expect(secondPayload.data).toHaveLength(0);
        } finally {
          await afterAction();
        }

        await visitTableActivityFeed(page, commentsTable);
        const secondActivity = await getFeedItemByText(
          page,
          secondActivityText
        );
        await secondActivity.click();
        await waitForAllLoadersToDisappear(page);

        await expect(page.getByText(editedFirstReply)).not.toBeVisible();
        await expect(page.getByText(subsequentReply)).not.toBeVisible();
      });
    });
  }
);
