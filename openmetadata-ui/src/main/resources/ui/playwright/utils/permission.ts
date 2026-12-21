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
import { APIRequestContext, Page } from '@playwright/test';
import {
  DATA_CONSUMER_RULES,
  ORGANIZATION_POLICY_RULES,
  VIEW_ALL_RULE,
} from '../constant/permission';
import { PolicyClass } from '../support/access-control/PoliciesClass';
import { RolesClass } from '../support/access-control/RolesClass';
import { UserClass } from '../support/user/UserClass';
import { getApiContext, redirectToHomePage } from './common';

let policy: PolicyClass;
let role: RolesClass;

export const initializePermissions = async (
  page: Page,
  effect: 'allow' | 'deny',
  operations: string[],
  resources: string[] = ['All']
) => {
  await redirectToHomePage(page);
  const { apiContext } = await getApiContext(page);

  policy = new PolicyClass();

  const policyRules = [
    ...VIEW_ALL_RULE,
    {
      name: `Global${effect}AllOperationsPolicy`,
      resources,
      operations,
      effect,
    },
  ];

  await policy.create(apiContext, policyRules);

  role = new RolesClass();
  await role.create(apiContext, [policy.responseData.name]);

  return { apiContext, policy, role };
};

export const setupUserWithPolicy = async (
  apiContext: APIRequestContext,
  user: UserClass,
  policy: PolicyClass,
  role: RolesClass,
  policyRules: Array<{
    name: string;
    resources: string[];
    operations: string[];
    effect: string;
  }>
) => {
  await user.create(apiContext, false);
  const pol = await policy.create(apiContext, policyRules);
  const rol = await role.create(apiContext, [pol.fullyQualifiedName]);
  await user.patch({
    apiContext,
    patchData: [
      {
        op: 'add',
        path: '/roles/0',
        value: { id: rol.id, type: 'role', name: rol.name },
      },
    ],
  });
};

export const assignRoleToUser = async (page: Page, testUser: UserClass) => {
  const { apiContext } = await getApiContext(page);

  await testUser.patch({
    apiContext,
    patchData: [
      {
        op: 'replace',
        path: '/roles',
        value: [
          {
            id: role.responseData.id,
            type: 'role',
            name: role.responseData.name,
          },
        ],
      },
    ],
  });
};

export const updateDefaultDataConsumerPolicy = async (
  apiContext: APIRequestContext
) => {
  const dataConsumerRoleResponse = await apiContext
    .get('/api/v1/policies/name/DataConsumerPolicy')
    .then((response) => response.json());

  await apiContext.patch(`/api/v1/policies/${dataConsumerRoleResponse.id}`, {
    data: [
      {
        op: 'replace',
        path: '/rules',
        value: DATA_CONSUMER_RULES,
      },
    ],
    headers: {
      'Content-Type': 'application/json-patch+json',
    },
  });
};

export const updateDefaultOrganizationPolicy = async (
  apiContext: APIRequestContext
) => {
  const orgPolicyResponse = await apiContext
    .get('/api/v1/policies/name/OrganizationPolicy')
    .then((response) => response.json());

  await apiContext.patch(`/api/v1/policies/${orgPolicyResponse.id}`, {
    data: [
      {
        op: 'replace',
        path: '/rules',
        value: ORGANIZATION_POLICY_RULES,
      },
    ],
    headers: {
      'Content-Type': 'application/json-patch+json',
    },
  });
};

export const cleanupPermissions = async (apiContext: APIRequestContext) => {
  if (role?.responseData?.id) {
    await role.delete(apiContext);
  }
  if (policy?.responseData?.id) {
    await policy.delete(apiContext);
  }
};
