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
import { APIRequestContext, expect } from '@playwright/test';
import { ACTION_TIMEOUT } from '../constant/common';

const RBAC_PREFERENCES = '/api/v1/rbac/preferences';

const readSearchEnforcement = async (apiContext: APIRequestContext) => {
  const response = await apiContext.get(RBAC_PREFERENCES);
  if (!response.ok()) {
    throw new Error(
      `Unable to read RBAC preferences: ${response.status()} ${await response.text()}`
    );
  }
  const preferences = await response.json();

  return Boolean(preferences.policyEnforcement?.search?.enabled);
};

export const enableDisableSearchRBAC = async (
  apiContext: APIRequestContext,
  enable: boolean
) => {
  // Callers re-assert this per test, so skip the write and the poll on a no-op.
  if ((await readSearchEnforcement(apiContext)) === enable) {
    return;
  }

  const updateResponse = await apiContext.patch(RBAC_PREFERENCES, {
    data: [
      {
        op: 'replace',
        path: '/policyEnforcement/search/enabled',
        value: enable,
      },
    ],
    headers: { 'Content-Type': 'application/json-patch+json' },
  });
  if (!updateResponse.ok()) {
    throw new Error(
      `Unable to update search RBAC: ${updateResponse.status()} ${await updateResponse.text()}`
    );
  }

  await expect
    .poll(() => readSearchEnforcement(apiContext), {
      message: `Search RBAC setting did not become ${String(enable)}`,
      timeout: ACTION_TIMEOUT,
    })
    .toBe(enable);
};
