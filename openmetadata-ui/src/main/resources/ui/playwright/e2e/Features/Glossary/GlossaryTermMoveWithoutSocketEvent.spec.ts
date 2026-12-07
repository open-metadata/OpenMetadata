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
import { migratedTo } from '../../../constant/migration';
import { Glossary } from '../../../support/glossary/Glossary';
import { GlossaryTerm } from '../../../support/glossary/GlossaryTerm';
import { performAdminLogin } from '../../../utils/admin';
import { okJson } from '../../../utils/apiResponse';
import { getApiContext, redirectToHomePage } from '../../../utils/common';
import { pickGlossaryTermInField } from '../../../utils/glossaryPicker';
import { waitForResponseWithStatus } from '../../../utils/waitHelpers';
import { createWebSocketMock } from '../../../utils/websocket';
import { expect, test } from '../../fixtures/pages';

/**
 * The move-completion websocket event is best-effort: a socket reconnect or a pod without a relay
 * drops it. The Change Parent modal must still learn the move finished instead of spinning forever.
 */
test.describe(
  'Glossary term move without a websocket completion event',
  { tag: ['@Features', '@Governance'] },
  () => {
    let glossary: Glossary;
    let target: GlossaryTerm;
    let moved: GlossaryTerm;

    test.beforeAll('Create glossary and terms', async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      glossary = new Glossary();
      target = new GlossaryTerm(glossary);
      moved = new GlossaryTerm(glossary);
      await glossary.create(apiContext);
      await target.create(apiContext);
      await moved.create(apiContext);
      await afterAction();
    });

    test.afterAll('Delete glossary', async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      await glossary.delete(apiContext);
      await afterAction();
    });

    test(
      'Change Parent completes when the move event never reaches the browser',
      migratedTo.browser(
        'src/test/browser/glossary/GlossaryTermHeaderActions.browser.test.tsx'
      ),
      async ({ page }) => {
        const socket = createWebSocketMock();

        try {
          await test.step('Connect a socket that never relays server events', async () => {
            await socket.setup(page);
            await redirectToHomePage(page);
            await moved.visitEntityPage(page);
          });

          const modal = page.getByTestId('change-parent-hierarchy-modal');

          await test.step('Move the term under another term', async () => {
            await page.getByTestId('manage-button').click();
            await page.getByTestId('change-parent-button').click();
            await expect(modal).toBeVisible();

            await pickGlossaryTermInField(
              page,
              modal.getByTestId('change-parent-select'),
              {
                name: target.data.name,
                displayName: target.data.displayName,
                fullyQualifiedName: target.responseData.fullyQualifiedName,
              }
            );

            const moveResponse = waitForResponseWithStatus(
              page,
              (response) =>
                response
                  .url()
                  .includes(
                    `/api/v1/glossaryTerms/${moved.responseData.id}/moveAsync`
                  ) && response.request().method() === 'PUT',
              202
            );
            await modal.getByTestId('save-button').click();
            await moveResponse;
          });

          const movedFqn =
            await test.step('The server has the term under its new parent', async () => {
              const { apiContext, afterAction } = await getApiContext(page);
              let fqn = '';
              await expect
                .poll(
                  async () => {
                    const res = await apiContext.get(
                      `/api/v1/glossaryTerms/${moved.responseData.id}`
                    );
                    expect(res.ok()).toBe(true);
                    const term = await okJson<{
                      fullyQualifiedName: string;
                      parent?: { id: string };
                    }>(res, 'term');
                    fqn = term.fullyQualifiedName;

                    return term.parent?.id;
                  },
                  { timeout: 15_000, intervals: [500, 1_000, 2_000] }
                )
                .toBe(target.responseData.id);
              await afterAction();

              return fqn;
            });

          await test.step('The modal closes itself and opens the moved term', async () => {
            await expect(page).toHaveURL(
              (url) =>
                decodeURIComponent(url.pathname) === `/glossary/${movedFqn}`
            );
            await expect(
              page.getByTestId('entity-header-display-name')
            ).toHaveText(moved.data.displayName);
            await expect(modal).toBeHidden();
          });
        } finally {
          socket.cleanup();
        }
      }
    );
  }
);
