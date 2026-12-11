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

import { APIRequestContext } from '@playwright/test';
import { test as base } from '../support/fixtures/userPages';
import { UserClass } from '../support/user/UserClass';
import { getWorkerAdminAPIContext } from './common';

/** The page-role fixtures plus an authenticated admin API context; a page's own request context carries no token. */
export const test = base.extend<{ apiContext: APIRequestContext }>({
  apiContext: async ({ browser: _browser }, use) => {
    await use(await getWorkerAdminAPIContext());
  },
});

export { expect } from '@playwright/test';

/**
 * A user holding the system Data Steward role itself. The `dataStewardPage` fixture mints its own role from a copy of
 * the rules in `DATA_STEWARD_RULES`, which can drift from the shipped policy, so a test about what the shipped role
 * may do needs the real one.
 */
export const createDataStewardUser = async (apiContext: APIRequestContext) => {
  const user = new UserClass();
  await user.create(apiContext, false);

  const role = await apiContext
    .get('/api/v1/roles/name/DataSteward')
    .then((response) => response.json());
  const response = await apiContext.patch(
    `/api/v1/users/${user.responseData.id}`,
    {
      data: [
        { op: 'add', path: '/roles/0', value: { id: role.id, type: 'role' } },
      ],
      headers: { 'Content-Type': 'application/json-patch+json' },
    }
  );
  if (!response.ok()) {
    throw new Error(
      `Assigning the Data Steward role returned ${response.status()}: ${await response.text()}`
    );
  }

  return user;
};
