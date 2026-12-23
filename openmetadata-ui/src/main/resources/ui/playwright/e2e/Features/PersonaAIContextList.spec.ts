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
/**
 * E2E tests for Context Center → AI Context persona table: toggling a persona's context from the
 * table and the backend state it leaves behind, as an admin and as the seeded Data Consumer.
 */
import { Request, Response } from '@playwright/test';
import { expect, test } from '../../support/fixtures/userPages';
import { PersonaClass } from '../../support/persona/PersonaClass';
import { UserClass } from '../../support/user/UserClass';
import { getDefaultAdminAPIContext } from '../../utils/common';
import { findPersonaAIContextRow } from '../../utils/personaAIContext';

const STATUS_PATH = '/api/v1/personas/aiContext/status';
const ASSIGNED_USER_COUNT = 2;

const isStatusRequest = (request: Request) =>
  new URL(request.url()).pathname === STATUS_PATH && request.method() === 'GET';

test.describe.serial('Persona AI Context — persona table', () => {
  let persona: PersonaClass;
  let assignedUsers: UserClass[];

  test.beforeAll(
    'Create a persona with assigned users',
    async ({ browser }) => {
      // beforeAll can run more than once per worker, so state is rebuilt here, not at describe scope.
      persona = new PersonaClass();
      assignedUsers = Array.from(
        { length: ASSIGNED_USER_COUNT },
        () => new UserClass()
      );
      const { apiContext, afterAction } = await getDefaultAdminAPIContext(
        browser
      );
      await Promise.all(
        assignedUsers.map((user) => user.create(apiContext, false))
      );
      await persona.create(
        apiContext,
        assignedUsers.map((user) => user.responseData.id)
      );
      await afterAction();
    }
  );

  test.afterAll('Remove the persona and its users', async ({ browser }) => {
    const { apiContext, afterAction } = await getDefaultAdminAPIContext(
      browser
    );
    await persona.delete(apiContext);
    await Promise.all(assignedUsers.map((user) => user.delete(apiContext)));
    await afterAction();
  });

  test('toggling Enabled saves it to the backend without opening the persona', async ({
    adminPage: page,
    browser,
  }) => {
    const row = await findPersonaAIContextRow(page, persona.data.name);

    const saved = page.waitForResponse(
      (response: Response) =>
        new URL(response.url()).pathname ===
          `/api/v1/personas/${persona.responseData.id}/aiContext` &&
        response.request().method() === 'PUT'
    );
    await row
      .getByTestId(`ai-context-persona-enabled-${persona.data.name}`)
      .click();
    const response = await saved;

    expect(response.ok()).toBe(true);
    await expect(
      page.getByTestId('context-center-ai-context-page')
    ).toBeVisible();

    const { apiContext, afterAction } = await getDefaultAdminAPIContext(
      browser
    );
    const stored = await apiContext.get(
      `/api/v1/personas/${persona.responseData.id}/aiContext`
    );
    expect((await stored.json()).enabled).toBe(false);
    await afterAction();
  });

  test('a non-admin cannot toggle context and never requests cache status', async ({
    dataConsumerPage: page,
  }) => {
    const statusRequests: string[] = [];
    page.on('request', (request) => {
      if (isStatusRequest(request)) {
        statusRequests.push(request.url());
      }
    });

    const row = await findPersonaAIContextRow(page, persona.data.name);

    await expect(row.getByRole('switch')).toBeDisabled();
    expect(statusRequests).toHaveLength(0);
  });
});
