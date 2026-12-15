/*
 *  Copyright 2024 Collate.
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
import { APIRequestContext, Locator, Page } from '@playwright/test';
import { ACTION_TIMEOUT } from '../../constant/common';
import { migratedTo } from '../../constant/migration';
import { ApiEndpointClass } from '../../support/entity/ApiEndpointClass';
import { DatabaseClass } from '../../support/entity/DatabaseClass';
import { TableClass } from '../../support/entity/TableClass';
import { expect, test as base } from '../../support/fixtures/base';
import { UserClass } from '../../support/user/UserClass';
import {
  FEED_ITEM_TIMEOUT,
  insertActivityEventForTest,
} from '../../utils/activityAPI';
import { clickFeedReaction } from '../../utils/activityFeed';
import { performAdminLogin } from '../../utils/admin';
import {
  getApiContext,
  redirectToHomePage,
  uuid,
  visitOwnProfilePage,
} from '../../utils/common';
import { waitForAllLoadersToDisappear } from '../../utils/entity';
import { editDisplayName } from '../../utils/user';

const test = base;
test.use({ storageState: undefined });

const adminUser = new UserClass();

const waitForConversationMaterialization = async ({
  apiContext,
  entityLink,
  threadId,
  message,
}: {
  apiContext: APIRequestContext;
  entityLink: string;
  threadId?: string;
  message?: string;
}) => {
  await expect
    .poll(
      async () => {
        const response = await apiContext.get('/api/v1/conversations', {
          params: {
            entityLink,
          },
        });

        if (!response.ok()) {
          throw new Error(
            `HTTP ${response.status()} querying ${response.url()}`
          );
        }

        const payload = await response.json();

        return (payload.data ?? []).some(
          (thread: { id?: string; message?: string }) =>
            thread.id === threadId || thread.message === message
        );
      },
      {
        timeout: 30_000,
        intervals: [1_000, 2_000, 5_000],
      }
    )
    .toBe(true);
};

// Mirrors PAGE_SIZE_BASE in src/constants/constants.ts. The widget renders the
// first PAGE_SIZE_BASE events and only shows "View More" beyond that, so seeding

// The landing page's activity widget is no longer `FeedWidget`: the persona grid
// renders `TeamActivityWidget` on `KnowledgePanel.ActivityFeed`, a topic card with
// none of the old widget's header, sort dropdown or `#feedWidgetData` body. The suite
// that drove those is gone rather than rewritten -- what it covered (sort filters,
// reactions, the reply drawer) belongs to FeedWidget, which still exists but is not on
// this page. The new card is covered in Features/LandingPageWidgets/LandingPageTopicWidgets.spec.ts.

test.describe('Mention notifications in Notification Box', () => {
  let adminUser: UserClass;
  let user1: UserClass;
  let entity: TableClass;

  const test = base.extend<{
    adminPage: Page;
    user1Page: Page;
  }>({
    adminPage: async ({ browser }, use) => {
      const page = await browser.newPage({ storageState: undefined });
      await adminUser.signIn(page);
      await use(page);
      await page.close();
    },
    user1Page: async ({ browser }, use) => {
      const page = await browser.newPage({ storageState: undefined });
      await user1.signIn(page);
      await use(page);
      await page.close();
    },
  });

  test.beforeAll('Setup entities and users', async ({ browser }) => {
    adminUser = new UserClass();
    user1 = new UserClass();
    entity = new TableClass();

    const { apiContext, afterAction } = await performAdminLogin(browser);

    await adminUser.create(apiContext);
    await adminUser.setAdminRole(apiContext);
    await user1.create(apiContext);
    await entity.create(apiContext);

    await apiContext.post('/api/v1/conversations', {
      data: {
        message: 'Initial conversation thread for mention test',
        about: `<#E::table::${entity.entityResponseData.fullyQualifiedName}>`,
      },
    });

    const feedUrl = `/api/v1/conversations?entityLink=${encodeURIComponent(
      `<#E::table::${entity.entityResponseData.fullyQualifiedName}>`
    )}&limit=25`;

    await expect
      .poll(
        async () => {
          const response = await apiContext.get(feedUrl);
          const data = await response.json();

          return (data.data ?? []).some((thread: { message?: string }) =>
            thread.message?.includes(
              'Initial conversation thread for mention test'
            )
          );
        },
        { timeout: 60_000, intervals: [2_000] }
      )
      .toBe(true);

    await afterAction();
  });

  test(
    'Mention notification shows correct user details in Notification box',
    migratedTo.split(
      'src/test/browser/activity-feed/ActivityFeedMentions.browser.test.tsx',
      'ConversationResourceIT#testReplyMentionListsTheConversationForTheMentionedUser'
    ),
    async ({ adminPage, user1Page }) => {
      const mentionReplyMarker = `mention-reply-${uuid()}`;

      await test.step('User1 mentions admin user in a reply', async () => {
        await entity.visitEntityPage(user1Page);
        const conversationsResponse = user1Page.waitForResponse(
          (response) =>
            new URL(response.url()).pathname === '/api/v1/conversations' &&
            response.request().method() === 'GET'
        );
        await user1Page.getByTestId('activity_feed').click();
        await conversationsResponse;
        await waitForAllLoadersToDisappear(user1Page);

        const seededThread = user1Page
          .locator('[data-testid="message-container"]')
          .filter({ hasText: 'Initial conversation thread for mention test' })
          // The conversation renders twice: as the list card and again in the
          // open thread panel, which is the one carrying the reply composer.
          .filter({ hasNot: user1Page.getByTestId('comments-input-field') });

        await expect(seededThread).toBeVisible({ timeout: ACTION_TIMEOUT });
        await seededThread.click();

        await waitForAllLoadersToDisappear(user1Page);

        await user1Page.getByTestId('comments-input-field').click();

        const editorLocator = user1Page.locator(
          '[data-testid="editor-wrapper"] [contenteditable="true"].ql-editor'
        );
        await editorLocator.fill('Hey ');

        await editorLocator.click();

        await user1Page.keyboard.press('@');
        const userSuggestionsResponse = user1Page.waitForResponse(
          (response) => {
            const url = response.url();

            return (
              url.includes('/api/v1/search/query') &&
              url.includes(adminUser.responseData.displayName)
            );
          }
        );
        await editorLocator.pressSequentially(
          adminUser.responseData.displayName
        );
        await userSuggestionsResponse;

        await user1Page
          .locator(`[data-value="@${adminUser.responseData.name}"]`)
          .first()
          .click();

        await editorLocator.pressSequentially(`, ${mentionReplyMarker}`);

        await expect(
          user1Page.locator('[data-testid="send-button"]')
        ).toBeVisible();
        await expect(
          user1Page.locator('[data-testid="send-button"]')
        ).not.toBeDisabled();

        const postMentionResponse = user1Page.waitForResponse(
          '/api/v1/conversations/*/replies'
        );
        await user1Page.locator('[data-testid="send-button"]').click();
        await postMentionResponse;

        const { apiContext, afterAction } = await getApiContext(adminPage);

        try {
          await expect
            .poll(
              async () => {
                const response = await apiContext.get('/api/v1/conversations', {
                  params: {
                    filterType: 'MENTIONS',
                    limit: 25,
                    userId: adminUser.responseData.id,
                  },
                });
                const payload = await response.json();

                return (payload.data ?? []).some(
                  (conversation: { replies?: Array<{ message?: string }> }) =>
                    (conversation.replies ?? []).some((reply) =>
                      reply.message?.includes(mentionReplyMarker)
                    )
                );
              },
              { timeout: 30_000, intervals: [1_000, 2_000] }
            )
            .toBe(true);
        } finally {
          await afterAction();
        }
      });

      await test.step('Admin user checks notification for correct user and timestamp', async () => {
        await adminPage.reload({ waitUntil: 'domcontentloaded' });
        await waitForAllLoadersToDisappear(adminPage);
        const notificationBell = adminPage.getByTestId('task-notifications');

        await expect(notificationBell).toBeVisible();

        const feedResponseForNotifications = adminPage.waitForResponse(
          `/api/v1/tasks/assigned?*status=Open*`
        );

        await notificationBell.click();
        await feedResponseForNotifications;
        const notificationBox = adminPage.locator('.notification-box');

        await expect(notificationBox).toBeVisible();

        const mentionsTab = notificationBox.getByRole('tab', {
          name: /Mentions/,
        });

        const mentionsFeedResponse = adminPage.waitForResponse(
          (response) =>
            response.url().includes('/api/v1/conversations') &&
            response.url().includes('filterType=MENTIONS')
        );

        await mentionsTab.click();
        await mentionsFeedResponse;

        const mentionsList = adminPage
          .getByRole('tabpanel', { name: 'Mentions' })
          .getByRole('list');

        await expect(mentionsList).toBeVisible();

        const mentionNotificationItem = mentionsList
          .getByRole('listitem')
          .filter({
            has: adminPage.getByTestId(
              'notification-link-' +
                (entity.entity.displayName || entity.entity.name)
            ),
          });

        const mentionNotificationText =
          await mentionNotificationItem.textContent();

        expect(mentionNotificationText?.toLowerCase()).toContain(
          user1.responseData.name.toLowerCase()
        );
        expect(mentionNotificationText?.toLowerCase()).not.toContain(
          adminUser.responseData.name.toLowerCase()
        );

        const mentionNotificationLink = mentionNotificationItem.locator(
          '[data-testid^="notification-link-"]'
        );

        const navigationPromise = adminPage.waitForURL(/activity_feed/, {
          waitUntil: 'domcontentloaded',
        });
        await mentionNotificationLink.click();
        await navigationPromise;

        expect(adminPage.url()).toContain('activity_feed');
        expect(adminPage.url()).toContain('/all');
      });

      await test.step('Update user display name and verify reaction tooltip', async () => {
        test.slow();
        const newDisplayName = `UpdatedName${uuid()}`;

        // Go to profile and update name
        await redirectToHomePage(user1Page);
        await visitOwnProfilePage(user1Page);
        await editDisplayName(user1Page, newDisplayName);

        // Go back to entity
        await entity.visitEntityPage(user1Page);

        await user1Page.getByTestId('activity_feed').click();
        await waitForAllLoadersToDisappear(user1Page);

        const message = user1Page
          .locator('[data-testid="message-container"]')
          .filter({ hasText: 'Initial conversation thread for mention test' })
          // The conversation renders twice: as the list card and again in the
          // open thread panel, which is the one carrying the reply composer.
          .filter({ hasNot: user1Page.getByTestId('comments-input-field') });
        await expect(message).toBeVisible();

        const reactionResponse = user1Page.waitForResponse(
          (response) =>
            /\/api\/v1\/conversations\/[^/]+\/reaction\/rocket$/.test(
              new URL(response.url()).pathname
            ) && response.request().method() === 'PUT'
        );
        await message
          .locator('[data-testid="feed-card-footer"]')
          .filter({ has: user1Page.locator('[data-testid="reply-button"]') })
          .locator('[data-testid="add-reactions"]')
          .click();
        await clickFeedReaction(user1Page, 'rocket');
        await reactionResponse;

        const emojiButton = message
          .locator('[data-testid="emoji-button"]')
          .last();
        await emojiButton.hover();

        const tooltip = user1Page.getByTestId('popover-content');
        await expect(tooltip).toBeVisible();
        await expect(tooltip).toContainText(newDisplayName);
        await expect(tooltip).toContainText('reacted with');

        if (newDisplayName !== user1.responseData.name) {
          await expect(tooltip).not.toContainText(user1.responseData.name);
        }
      });
    }
  );
});

const CHINESE_MENTION_THREAD_MESSAGE =
  'Initial conversation for Chinese character encoding test';

test.describe('Mentions: Chinese character encoding in activity feed', () => {
  const database = new DatabaseClass();
  const endpointName = `测试Endpoint-${uuid()}`;
  const apiEndpoint = new ApiEndpointClass({ name: endpointName });
  let schemaFqn: string;
  const userName = `测试-${uuid()}`;
  const chineseMentionUser = new UserClass({
    firstName: userName,
    lastName: '',
    email: `activity-feed-mention-${uuid()}@example.com`,
    password: 'User@OMD123',
  });

  test.beforeAll(
    'Create database, schema, and user with Chinese name',
    async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);

      await database.create(apiContext);
      await apiEndpoint.create(apiContext);
      await adminUser.create(apiContext);
      schemaFqn = database.schemaResponseData.fullyQualifiedName;
      await chineseMentionUser.create(apiContext);

      const adminMention = `<#E::user::${adminUser.responseData.fullyQualifiedName}>`;
      const conversationResponse = await apiContext.post(
        '/api/v1/conversations',
        {
          data: {
            message: `${CHINESE_MENTION_THREAD_MESSAGE} ${adminMention}`,
            about: `<#E::databaseSchema::${schemaFqn}>`,
          },
        }
      );
      const conversation = await conversationResponse.json();
      await waitForConversationMaterialization({
        apiContext,
        entityLink: `<#E::databaseSchema::${schemaFqn}>`,
        threadId: conversation.id,
        message: CHINESE_MENTION_THREAD_MESSAGE,
      });

      await afterAction();
    }
  );

  test.afterAll('Cleanup chinese mention fixtures', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);

    try {
      await apiEndpoint.delete(apiContext);
      await database.delete(apiContext);
      await chineseMentionUser.delete(apiContext);
      await adminUser.delete(apiContext);
    } finally {
      await afterAction();
    }
  });

  test.beforeEach(async ({ page }) => {
    await adminUser.signIn(page);
    await redirectToHomePage(page);
  });

  const openReplyEditor = async (page: Page) => {
    const feedPromise = page.waitForResponse((response) => {
      const url = response.url();
      return (
        url.includes('/api/v1/conversations') &&
        url.includes('entityLink=') &&
        response.request().method() === 'GET'
      );
    });

    await page.goto(`/databaseSchema/${schemaFqn}/activity_feed/mentions`, {
      waitUntil: 'domcontentloaded',
    });
    await feedPromise;
    await waitForAllLoadersToDisappear(page);

    // The All tab interleaves change-events with conversations and auto-selects
    // whichever is newest, and change-events carry no editor at all. Never
    // assume the seeded thread is already open — select it explicitly, so the
    // editor's presence is a real assertion rather than a race on seed order.
    const seededThread = page
      .locator(
        '[data-testid="message-container"], [data-testid="feed-reply-card"]'
      )
      .filter({ hasText: CHINESE_MENTION_THREAD_MESSAGE })
      .first();

    await expect(seededThread).toBeVisible({ timeout: ACTION_TIMEOUT });
    await seededThread.click();
    await waitForAllLoadersToDisappear(page);

    const commentInput = page.getByTestId('comments-input-field');
    await expect(commentInput).toBeVisible({ timeout: 10000 });
    await commentInput.click();

    const editorLocator = page.locator(
      '[data-testid="editor-wrapper"] .ProseMirror, [data-testid="editor-wrapper"] [contenteditable="true"].ql-editor'
    );
    await expect(editorLocator.filter({ visible: true })).not.toHaveCount(0, {
      timeout: 10000,
    });

    return editorLocator.first();
  };

  const selectHashSuggestion = async (
    page: Page,
    editorLocator: ReturnType<Page['locator']>,
    label: string
  ) => {
    await expect(editorLocator).toBeVisible();

    const editorText = await editorLocator.textContent();
    if (editorText?.includes(`#${label}`)) {
      return;
    }

    const hashtagItem = page
      .locator('.hashtag-item')
      .filter({ hasText: label })
      .first();

    if (await hashtagItem.isVisible().catch(() => false)) {
      await hashtagItem.click();

      return;
    }

    const dropdown = page.locator('.suggestion-menu-wrapper');
    if (await dropdown.isVisible().catch(() => false)) {
      await page.keyboard.press('ArrowDown');
      await page.keyboard.press('Enter');
    }
  };

  test(
    'Should encode the chinese character while mentioning api endpoint',
    migratedTo.browser(
      'src/test/browser/activity-feed/ActivityFeedMentions.browser.test.tsx'
    ),
    async ({ page }) => {
      const editorLocator = await openReplyEditor(page);

      await editorLocator.fill('Check ');

      await editorLocator.click();

      await page.keyboard.press('#');
      const endpointSuggestionsResponse = page.waitForResponse((response) => {
        const url = response.url();
        return (
          url.includes('/api/v1/search/query') &&
          url.includes(encodeURIComponent(endpointName))
        );
      });

      await editorLocator.pressSequentially(endpointName);
      await endpointSuggestionsResponse;

      await selectHashSuggestion(page, editorLocator, endpointName);

      await expect(page.locator('[data-testid="send-button"]')).toBeVisible();
      await expect(
        page.locator('[data-testid="send-button"]')
      ).not.toBeDisabled();

      const postMentionResponse = page.waitForResponse(
        '/api/v1/conversations/*/replies'
      );
      await page.locator('[data-testid="send-button"]').click();
      await postMentionResponse;

      const replyCard = page
        .getByTestId('feed-reply-card')
        .filter({ hasText: `Check #${endpointName}` });
      await expect(replyCard).toBeVisible();

      await expect(replyCard.getByTestId('viewer-container')).toHaveText(
        `Check #${endpointName}`
      );
    }
  );
});

// Regressions introduced by the Task-redesign refactor (PR #25894): the entity
// "All" tab merged activity change-events with conversations as an either-or,
// hiding conversations, and the right-panel reply double-posted. These guard the fixes.
test.describe('ActivityFeed: activity + conversation merge (regression #25894)', () => {
  let adminUser: UserClass;
  let entity: TableClass;
  const conversationMessage = `Merge regression conversation ${uuid()}`;
  const conversationMessage2 = `Second regression conversation ${uuid()}`;
  // Run-unique so the seeded change-event can be pinned by text. Matching the
  // generic "created" header instead would also match the table's own auto
  // "Created" event if the consumer happens to deliver it mid-run, and every
  // worker in a shard shares one database.
  const activityMarker = `Merge regression activity ${uuid()}`;

  const test = base.extend<{ adminPage: Page }>({
    adminPage: async ({ browser }, use) => {
      const page = await browser.newPage({ storageState: undefined });
      await adminUser.signIn(page);
      await use(page);
      await page.close();
    },
  });

  const openActivityFeedTab = async (page: Page) => {
    await entity.visitEntityPage(page);
    await page.getByTestId('activity_feed').click();
    await waitForAllLoadersToDisappear(page);

    // Scoped to #feedData throughout: the right-hand panel renders
    // message-container for the selected item, so an unscoped match could be
    // satisfied by the panel and would not prove both kinds share the list.
    return page.locator('#feedData [data-testid="message-container"]');
  };

  // The list is merged from two independent fetches (/api/v1/conversations and
  // /api/v1/activity) and re-sorts — moving the auto-selection with it — as each
  // one lands. Anything asserting on order, counts or the active item has to
  // wait for BOTH kinds to be on screen first, or it races the slower response.
  const waitForBothFeedKinds = async (feedList: Locator) => {
    await expect(feedList.filter({ hasText: conversationMessage })).toBeVisible(
      { timeout: FEED_ITEM_TIMEOUT }
    );
    await expect(feedList.filter({ hasText: activityMarker })).toBeVisible({
      timeout: FEED_ITEM_TIMEOUT,
    });
  };

  test.beforeAll(
    'Setup entity and seeded conversation',
    async ({ browser }) => {
      test.setTimeout(test.info().timeout * 3);

      adminUser = new UserClass();
      entity = new TableClass();

      const { apiContext, afterAction } = await performAdminLogin(browser);

      await adminUser.create(apiContext);
      await adminUser.setAdminRole(apiContext);
      await entity.create(apiContext);

      // Seed the change-event directly instead of waiting for the table's own
      // auto "Created" event to arrive through the ActivityFeedAlert consumer.
      // That consumer ticks on its pollInterval, drains at most batchSize
      // change_event rows per tick, and parks on any commit-order offset gap —
      // so on an AUT running the whole suite in parallel the backlog puts the
      // event arbitrarily far behind and no poll timeout here can outlast it.
      // Async delivery is the backend's contract (ActivityResourceIT); these
      // tests are about how the merged list renders.
      await insertActivityEventForTest(
        apiContext,
        entity,
        activityMarker,
        'EntityCreated'
      );

      for (const message of [conversationMessage, conversationMessage2]) {
        await apiContext.post('/api/v1/conversations', {
          data: {
            message,
            about: `<#E::table::${entity.entityResponseData.fullyQualifiedName}>`,
          },
        });
      }

      const feedUrl = `/api/v1/conversations?entityLink=${encodeURIComponent(
        `<#E::table::${entity.entityResponseData.fullyQualifiedName}>`
      )}&limit=25`;

      // Conversation writes synchronously, so this only covers read-your-write
      // lag on a loaded server — nothing here waits on an async pipeline.
      await expect
        .poll(
          async () => {
            const response = await apiContext.get(feedUrl);
            const data = await response.json();
            const messages = (data.data ?? []).map(
              (thread: { message?: string }) => thread.message
            );

            return (
              messages.includes(conversationMessage) &&
              messages.includes(conversationMessage2)
            );
          },
          { timeout: 30_000, intervals: [1_000] }
        )
        .toBe(true);

      await afterAction();
    }
  );

  test.afterAll('Cleanup', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);
    await entity.delete(apiContext);
    await adminUser.delete(apiContext);
    await afterAction();
  });

  test(
    'All tab shows BOTH the change-event activity and the conversation',
    migratedTo.browser(
      'src/test/browser/activity-feed/ActivityFeedMerge.browser.test.tsx'
    ),
    async ({ adminPage }) => {
      const feedList = await openActivityFeedTab(adminPage);

      // Conversation thread must be visible...
      await expect(
        feedList.filter({ hasText: conversationMessage })
      ).toBeVisible({ timeout: FEED_ITEM_TIMEOUT });

      // ...alongside the seeded change-event activity (from /api/v1/activity).
      // On the buggy either-or code these two never render together.
      await expect(feedList.filter({ hasText: activityMarker })).toBeVisible({
        timeout: FEED_ITEM_TIMEOUT,
      });
    }
  );

  test(
    'A change-event activity exposes its reply editor',
    migratedTo.browser(
      'src/test/browser/activity-feed/ActivityFeedMerge.browser.test.tsx'
    ),
    async ({ adminPage }) => {
      const feedList = await openActivityFeedTab(adminPage);
      await waitForBothFeedKinds(feedList);

      // Open the seeded change-event activity in the right panel. Scoped to
      // #feedData so this is the list card, not the panel's own copy.
      const activityCard = feedList.filter({ hasText: activityMarker });
      await activityCard.click();
      await waitForAllLoadersToDisappear(adminPage);

      await expect(
        adminPage.locator(
          '#activity-panel [data-testid="comments-input-field"]'
        )
      ).toBeVisible();
    }
  );

  test(
    'Replying to a conversation stays isolated to that thread',
    migratedTo.browser(
      'src/test/browser/activity-feed/ActivityFeedMerge.browser.test.tsx'
    ),
    async ({ adminPage }) => {
      const feedList = await openActivityFeedTab(adminPage);

      const newThreadCalls: string[] = [];
      const replyPostCalls: string[] = [];
      adminPage.on('request', (request) => {
        if (request.method() !== 'POST') {
          return;
        }
        const url = request.url().split('?')[0];
        if (/\/api\/v1\/conversations\/[^/]+\/replies$/.test(url)) {
          replyPostCalls.push(url);
        } else if (/\/api\/v1\/conversations$/.test(url)) {
          newThreadCalls.push(url);
        }
      });

      const feedListCount = () => feedList.count();

      // Loaders disappearing does not mean the merged list has rendered, and the
      // conversation alone is not enough either: the activity fetch lands
      // separately and would grow the list between the baseline and the
      // post-reply count. Both kinds have to be on screen before counting.
      await waitForBothFeedKinds(feedList);

      const seededConversation = feedList.filter({
        hasText: conversationMessage,
      });

      const countBeforeReply = await feedListCount();

      // Reply to the FIRST seeded conversation.
      const replyText = `Isolated reply ${uuid()}`;
      await seededConversation.click();
      await waitForAllLoadersToDisappear(adminPage);

      await adminPage.getByTestId('comments-input-field').click();
      await adminPage
        .locator(
          '[data-testid="editor-wrapper"] [contenteditable="true"].ql-editor'
        )
        .fill(replyText);

      const replyResponse = adminPage.waitForResponse(
        (response) =>
          response.request().method() === 'POST' &&
          /\/api\/v1\/conversations\/[^/]+\/replies$/.test(
            response.url().split('?')[0]
          )
      );
      await adminPage.locator('[data-testid="send-button"]').click();
      await replyResponse;
      await waitForAllLoadersToDisappear(adminPage);

      // Isolation is structural: exactly one post to the thread's own id, NO new
      // top-level thread created, and NO extra feed card injected — so the reply
      // can only ever belong to this one conversation.
      expect(replyPostCalls).toHaveLength(1);
      expect(newThreadCalls).toHaveLength(0);
      expect(await feedListCount()).toBe(countBeforeReply);

      // And it renders on its own thread.
      await expect(adminPage.getByText(replyText)).toBeVisible();
    }
  );

  test(
    'Activity is NOT fetched on the Tasks tab',
    migratedTo.browser(
      'src/test/browser/activity-feed/ActivityFeedMerge.browser.test.tsx'
    ),
    async ({ adminPage }) => {
      const feedList = await openActivityFeedTab(adminPage);

      // Switch away only once the ALL tab has fully settled, so its own activity
      // fetch cannot still be in flight when the listener below is attached.
      await waitForBothFeedKinds(feedList);

      await adminPage
        .getByTestId('global-setting-left-panel')
        .getByRole('button', { name: /tasks/i })
        .click();
      await waitForAllLoadersToDisappear(adminPage);
      await expect(adminPage).toHaveURL(/activity_feed\/tasks/);

      // Two different callers hit /activity/entity: the tab badge count via
      // useEntityFeedCounts with limit=0, which runs on every entity page load
      // whatever the tab, and the list fetch with limit=50, which is the one the
      // tab gates. Matching the endpoint alone caught the count request and
      // failed for the wrong reason, so match only a fetch that retrieves events.
      const isActivityListFetch = (url: string) =>
        url.includes('/api/v1/activity/entity/') &&
        !/[?&]limit=0(?:&|$)/.test(url);

      // Watch only after the switch has settled. Attaching the listener before
      // the click also caught the ALL tab's own activity fetch when that request
      // was still being issued as the switch happened.
      let activityFetchedOnTasks = false;
      adminPage.on('request', (request) => {
        if (isActivityListFetch(request.url())) {
          activityFetchedOnTasks = true;
        }
      });

      // Reload with Tasks active so every request below belongs to this tab.
      await adminPage.reload({ waitUntil: 'domcontentloaded' });
      await waitForAllLoadersToDisappear(adminPage);

      // Landing back on ALL would fetch activity legitimately and fail the
      // assertion for the wrong reason.
      await expect(adminPage).toHaveURL(/activity_feed\/tasks/);

      expect(activityFetchedOnTasks).toBe(false);
    }
  );

  test(
    'All badge, header and rendered list agree on the count',
    migratedTo.browser(
      'src/test/browser/activity-feed/ActivityFeedMerge.browser.test.tsx'
    ),
    async ({ adminPage }) => {
      // Each retry reopens the entity page.
      test.slow();

      // The "All" badge must equal the number of rendered items (conversations +
      // activity events) — not the old activity-only / double-counted value.
      // The badge is counted on page load and the list fetched when the tab
      // opens, so the table's own "Created" event, which the consumer delivers
      // at an arbitrary moment, can land between the two and leave them one
      // apart for good. Reopening the page refetches both together.
      let attempt = 0;
      let feedList = await openActivityFeedTab(adminPage);
      await expect(async () => {
        if (attempt++ > 0) {
          feedList = await openActivityFeedTab(adminPage);
        }
        await waitForBothFeedKinds(feedList);

        const rendered = await feedList.count();
        const allBadge = (
          await adminPage.getByTestId('left-panel-all-count').innerText()
        ).trim();

        expect(Number(allBadge)).toBe(rendered);
      }).toPass({ timeout: 90_000, intervals: [1_000, 2_000] });

      // With no tasks, the entity tab header total equals the same count.
      const renderedCount = await feedList.count();
      await expect(
        adminPage.getByRole('tab', { name: /activity feeds & tasks/i })
      ).toContainText(String(renderedCount));
    }
  );

  test(
    'Auto-selects the first (newest) item on load',
    migratedTo.browser(
      'src/test/browser/activity-feed/ActivityFeedMerge.browser.test.tsx'
    ),
    async ({ adminPage }) => {
      const items = await openActivityFeedTab(adminPage);

      // Both sources must have landed first. The merged list re-sorts as each one
      // arrives and the auto-selection follows the new top item, so asserting the
      // position mid-settle can catch the active card at index 1.
      await waitForBothFeedKinds(items);

      // The FIRST (newest) item is the auto-selected one — deterministically,
      // regardless of whether the conversation or activity request resolved first.
      // (Asserting the position, not the content, since a reply in an earlier test
      // can change which conversation is newest.)
      await expect(items.first().locator('.is-active')).toBeVisible();
      // ...and no item below it is the active one.
      await expect(
        adminPage.locator(
          '#feedData [data-testid="message-container"] .is-active'
        )
      ).toHaveCount(1);
    }
  );

  test(
    'Reacting to an activity updates its reactions in the right panel',
    migratedTo.browser(
      'src/test/browser/activity-feed/ActivityFeedMerge.browser.test.tsx'
    ),
    async ({ adminPage }) => {
      const feedList = await openActivityFeedTab(adminPage);
      await waitForBothFeedKinds(feedList);

      // Select the seeded change-event activity into the right panel.
      const activityCard = feedList.filter({ hasText: activityMarker }).first();
      await activityCard.click();
      await waitForAllLoadersToDisappear(adminPage);

      const panel = adminPage.locator('#activity-panel');
      await expect(panel).toBeVisible();

      await panel.locator('[data-testid="add-reactions"]').first().click();

      // The picker button's title is the ReactionType value (🎉 == "hooray"); it
      // fires PUT /api/v1/activity/{id}/reaction/hooray.
      const reactionResponse = adminPage.waitForResponse((response) =>
        /\/api\/v1\/activity\/[^/]+\/reaction\//.test(response.url())
      );
      await clickFeedReaction(adminPage, 'hooray');
      await reactionResponse;

      // The right panel must reflect the toggled reaction immediately (the fix:
      // the selected activity is kept in sync, not just the list copy).
      await expect(
        panel.locator('[data-testid="feed-reaction-container"]')
      ).toContainText('🎉', { timeout: 15_000 });
    }
  );
});

test.describe('ActivityFeed: conversation actions on the Activity tab', () => {
  let owner: UserClass;
  let entity: TableClass;
  const message = `Activity tab conversation ${uuid()}`;

  const test = base.extend<{ ownerPage: Page }>({
    ownerPage: async ({ browser }, use) => {
      const page = await browser.newPage({ storageState: undefined });
      await owner.signIn(page);
      await use(page);
      await page.close();
    },
  });

  test.beforeAll('Setup entity and conversation', async ({ browser }) => {
    test.setTimeout(test.info().timeout * 3);

    owner = new UserClass();
    entity = new TableClass();

    const { apiContext, afterAction } = await performAdminLogin(browser);
    await owner.create(apiContext);
    await owner.setAdminRole(apiContext);
    await entity.create(apiContext);

    await apiContext.post('/api/v1/conversations', {
      data: {
        message,
        about: `<#E::table::${entity.entityResponseData.fullyQualifiedName}>`,
      },
    });

    await afterAction();
  });

  test.afterAll('Cleanup', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);
    await entity.delete(apiContext);
    await owner.delete(apiContext);
    await afterAction();
  });

  test(
    'opens the reply drawer from the comment icon and keeps only Edit and Delete in the menu',
    migratedTo.browser(
      'src/test/browser/activity-feed/ActivityFeedMerge.browser.test.tsx'
    ),
    async ({ ownerPage }) => {
      await entity.visitEntityPage(ownerPage);
      await ownerPage.getByTestId('activity_feed').click();
      await waitForAllLoadersToDisappear(ownerPage);

      const card = ownerPage
        .locator('#feedData [data-testid="message-container"]')
        .filter({ hasText: message });
      await expect(card).toBeVisible({ timeout: FEED_ITEM_TIMEOUT });

      // The menu renders in a popover outside the card.
      await card.getByTestId('conversation-actions').click();
      await expect(ownerPage.getByRole('menuitem')).toHaveText([
        'Edit',
        'Delete',
      ]);
      await ownerPage.keyboard.press('Escape');

      // The drawer shows the comment input as the side panel does; the editor
      // opens, focused, from that input.
      await card.getByTestId('reply-button').click();
      const drawerComments = ownerPage.getByTestId('activity-feed-drawer');
      const editor = drawerComments.locator('[contenteditable="true"]');
      await expect(
        drawerComments.getByTestId('comments-input-field')
      ).toBeVisible();
      await expect(editor).toHaveCount(0);

      await drawerComments.getByTestId('comments-input-field').click();
      await expect(editor).toBeFocused();
    }
  );
});
