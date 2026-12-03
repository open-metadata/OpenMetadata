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
import { PLAYWRIGHT_BASIC_TEST_TAG_OBJ } from '../../constant/config';
import { migratedTo } from '../../constant/migration';
import { expect, test } from '../../support/fixtures/base';
import { performAdminLogin } from '../../utils/admin';
import { okJson } from '../../utils/apiResponse';
import {
  BOT_DETAILS,
  createBot,
  deleteBot,
  redirectToBotPage,
  searchBotFromSearchInput,
  tokenExpirationForDays,
  tokenExpirationUnlimitedDays,
  updateBotDetails,
  verifyGenerateTokenAPIContract,
} from '../../utils/bot';
import { uuid } from '../../utils/common';
import { waitForAllLoadersToDisappear } from '../../utils/entity';

// use the admin user to login
test.use({ storageState: 'playwright/.auth/admin.json' });

// The UI part in the browser test; token generation and the bot CRUD the page
// drives, each in its own Java IT (one `Class#method` per marker).
const botsPageMigration = () => {
  const split = migratedTo.split(
    'src/pages/BotsPageV1/BotsPageV1.browser.test.tsx',
    'UserResourceIT#test_generateToken_adminForBotUser_200_ok'
  );

  return {
    tag: split.tag,
    annotation: [
      ...split.annotation,
      ...[
        'BotResourceIT#post_botWithBotUser_200_OK',
        'BotResourceIT#patch_entityDisplayName_200',
        'BotResourceIT#patch_entityDescription_200_OK',
        'BotResourceIT#delete_entityAsAdmin_hardDelete_200',
      ].map((ref) => migratedTo.javaIT(ref).annotation),
    ],
  };
};

test.describe(
  'Bots Page should work properly',
  PLAYWRIGHT_BASIC_TEST_TAG_OBJ,
  () => {
    test(
      'Bots Page should work properly',
      // Email matching in the real index lives in the next test, kept here.
      botsPageMigration(),
      async ({ page }) => {
        await redirectToBotPage(page);

        await test.step('Verify ingestion bot delete button is always disabled', async () => {
          await searchBotFromSearchInput(page, 'ingestion');

          await expect(
            page.getByTestId('bot-delete-ingestion-bot')
          ).toBeDisabled();
        });

        await test.step('Create Bot', async () => {
          await createBot(page);
        });

        await test.step('Update display name and description', async () => {
          await updateBotDetails(page);
        });

        await redirectToBotPage(page);

        const searchInput = page.getByTestId('searchbar');
        const createdBotLink = page.getByTestId(
          `bot-link-${BOT_DETAILS.updatedBotName}`
        );

        await test.step('Search bot by display name', async () => {
          await searchBotFromSearchInput(page, BOT_DETAILS.updatedBotName);

          await expect(createdBotLink).toBeVisible();
        });

        await test.step('Search bot by bot name', async () => {
          await searchBotFromSearchInput(page, BOT_DETAILS.botName);

          await expect(createdBotLink).toBeVisible();
        });

        await test.step('Search bot by email', async () => {
          await searchBotFromSearchInput(page, BOT_DETAILS.botEmail);

          await expect(createdBotLink).toBeVisible();
        });

        await test.step('Search with no match shows empty state', async () => {
          await searchBotFromSearchInput(
            page,
            `${BOT_DETAILS.updatedBotName}-no-match`
          );

          await expect(
            page.getByTestId('search-error-placeholder')
          ).toBeVisible();
        });

        await test.step('Clear search restores full list', async () => {
          await searchInput.clear();
          await searchInput.fill('');
          await expect(searchInput).toHaveValue('');
          await waitForAllLoadersToDisappear(page);

          await expect(createdBotLink).toBeVisible();
        });

        await test.step('Verify generateToken API contract', async () => {
          await verifyGenerateTokenAPIContract(page);
        });

        await test.step('Update token expiration', async () => {
          await redirectToBotPage(page);
          await tokenExpirationForDays(page);
          await tokenExpirationUnlimitedDays(page);
        });

        await test.step('Delete Bot', async () => {
          await deleteBot(page);
        });
      }
    );

    // Browser tests only prove the page asks for email.keyword; this checks
    // the real user index answers it.
    test('Search bot by email in the real search index', async ({
      browser,
      page,
    }) => {
      const name = `pw-email-bot-${uuid()}`;
      const email = `${name}@mail.com`;
      const { apiContext, afterAction } = await performAdminLogin(browser);

      try {
        await okJson(
          await apiContext.put('/api/v1/users', {
            data: {
              email,
              name,
              isBot: true,
              botName: name,
              authenticationMechanism: {
                authType: 'JWT',
                config: { JWTTokenExpiry: 'Unlimited' },
              },
            },
          }),
          `Create bot user ${name}`
        );
        await okJson(
          await apiContext.post('/api/v1/bots', {
            data: { botUser: name, name },
          }),
          `Create bot ${name}`
        );

        // The user index refreshes asynchronously; wait until it holds the bot.
        await expect
          .poll(
            async () => {
              const body = await okJson<{ hits: { total: { value: number } } }>(
                await apiContext.get('/api/v1/search/query', {
                  params: { q: `name:"${name}"`, index: 'user_search_index' },
                }),
                'Search bot user'
              );

              return body.hits.total.value;
            },
            { timeout: 60_000, intervals: [1_000, 2_000, 5_000] }
          )
          .toBe(1);

        const botLink = page.getByTestId(`bot-link-${name}`);
        const ingestionBotRow = page.getByTestId('bot-delete-ingestion-bot');

        await redirectToBotPage(page);

        // The list keeps its old rows while a search loads, so start from a
        // result the email cannot match; the ingestion row leaving then proves
        // the email search has rendered.
        await searchBotFromSearchInput(page, 'ingestion-bot');

        await expect(ingestionBotRow).toBeVisible();
        await expect(botLink).toHaveCount(0);

        await searchBotFromSearchInput(page, email);

        await expect(ingestionBotRow).toHaveCount(0);
        await expect(botLink).toBeVisible();
      } finally {
        await apiContext.delete(`/api/v1/bots/name/${name}?hardDelete=true`);
        // Left behind when the bot create fails after the user create.
        await apiContext.delete(`/api/v1/users/name/${name}?hardDelete=true`);
        await afterAction();
      }
    });
  }
);
