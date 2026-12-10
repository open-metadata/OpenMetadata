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

import { Page } from '@playwright/test';
import { migratedTo } from '../../../constant/migration';
import { Domain } from '../../../support/domain/Domain';
import { expect, test as base } from '../../../support/fixtures/base';
import { UserClass } from '../../../support/user/UserClass';
import { performAdminLogin } from '../../../utils/admin';
import { redirectToHomePage } from '../../../utils/common';
import { searchDomainInDropdownTree } from '../../../utils/domainIsolationUtils';

// Issue #24180 — a user holding the seeded DomainOnlyAccessRole must only see their own
// domains in the navbar domain dropdown; admins see every domain. Both get "All Domains" (#36483),
// which only clears the filter: what a restricted user can see stays with their role.
const adminUser = new UserClass();
const restrictedUser = new UserClass();
const ownedDomainA = new Domain();
const ownedDomainB = new Domain();
const foreignDomain = new Domain();

const test = base.extend<{ adminPage: Page; restrictedUserPage: Page }>({
  adminPage: async ({ browser }, use) => {
    const page = await browser.newPage();
    try {
      await adminUser.signIn(page);
      await use(page);
    } finally {
      await page.close();
    }
  },
  restrictedUserPage: async ({ browser }, use) => {
    const page = await browser.newPage();
    try {
      await restrictedUser.signIn(page);
      await use(page);
    } finally {
      await page.close();
    }
  },
});

const openDomainDropdown = async (page: Page) => {
  await redirectToHomePage(page);
  // The navbar owns the domain scope switcher on every page now, home
  // included: the landing header that used to carry its own DomainScopeControl
  // (`domain-selector` + a `domain-selectable-tree` picker) is gone. Both
  // render the same tree, so only the trigger and search ids change.
  await page.getByTestId('domain-dropdown').click();
  await page
    .getByTestId('domain-dropdown-search')
    .waitFor({ state: 'visible' });
};

test.beforeAll('Setup domains, users and role binding', async ({ browser }) => {
  const { apiContext, afterAction } = await performAdminLogin(browser);

  await adminUser.create(apiContext);
  await adminUser.setAdminRole(apiContext);
  await restrictedUser.create(apiContext);

  await ownedDomainA.create(apiContext);
  await ownedDomainB.create(apiContext);
  await foreignDomain.create(apiContext);

  const roleResponse = await apiContext.get(
    '/api/v1/roles/name/DomainOnlyAccessRole'
  );
  const domainOnlyRole = await roleResponse.json();

  await restrictedUser.patch({
    apiContext,
    patchData: [
      {
        op: 'add',
        path: '/roles/-',
        value: {
          id: domainOnlyRole.id,
          type: 'role',
          name: domainOnlyRole.name,
        },
      },
      {
        op: 'add',
        path: '/domains',
        value: [
          {
            id: ownedDomainA.responseData.id,
            type: 'domain',
            name: ownedDomainA.responseData.name,
            fullyQualifiedName: ownedDomainA.responseData.fullyQualifiedName,
          },
          {
            id: ownedDomainB.responseData.id,
            type: 'domain',
            name: ownedDomainB.responseData.name,
            fullyQualifiedName: ownedDomainB.responseData.fullyQualifiedName,
          },
        ],
      },
    ],
  });

  await afterAction();
});

test.afterAll('Cleanup', async ({ browser }) => {
  const { apiContext, afterAction } = await performAdminLogin(browser);
  await ownedDomainA.delete(apiContext);
  await ownedDomainB.delete(apiContext);
  await foreignDomain.delete(apiContext);
  await restrictedUser.delete(apiContext);
  await adminUser.delete(apiContext);
  await afterAction();
});

test(
  'Restricted user sees only their own domains in the navbar dropdown',
  migratedTo.split(
    'src/test/browser/domains/NavbarDomainScope.browser.test.tsx',
    'DomainIsolationIT#test_domainListing_restrictedUserSeesOnlyOwnDomains'
  ),
  async ({ restrictedUserPage }) => {
    test.slow(true);

    await openDomainDropdown(restrictedUserPage);

    await expect(
      restrictedUserPage.getByTestId('tree-node-All Domains')
    ).toBeVisible();
    await expect(
      restrictedUserPage.getByTestId(
        `tree-node-${ownedDomainA.responseData.fullyQualifiedName}`
      )
    ).toBeVisible();
    await expect(
      restrictedUserPage.getByTestId(
        `tree-node-${ownedDomainB.responseData.fullyQualifiedName}`
      )
    ).toBeVisible();
    await expect(
      restrictedUserPage.getByTestId(
        `tree-node-${foreignDomain.responseData.fullyQualifiedName}`
      )
    ).toHaveCount(0);
  }
);

test(
  'Admin sees every domain and the All Domains option',
  migratedTo.split(
    'src/test/browser/domains/NavbarDomainScope.browser.test.tsx',
    'DomainIsolationIT#test_domainListing_restrictedUserSeesOnlyOwnDomains'
  ),
  async ({ adminPage }) => {
    test.slow(true);

    await openDomainDropdown(adminPage);

    const allDomainsNode = adminPage.getByTestId('tree-node-All Domains');

    await expect(allDomainsNode).toBeVisible();
    // Scope is All by default, so that row must read as the active one.
    await expect(allDomainsNode).toHaveAttribute('data-selected', 'true');

    await searchDomainInDropdownTree(adminPage, ownedDomainA);
    await expect(
      adminPage.getByTestId(
        `tree-node-${ownedDomainA.responseData.fullyQualifiedName}`
      )
    ).toBeVisible();

    await searchDomainInDropdownTree(adminPage, foreignDomain);
    await expect(
      adminPage.getByTestId(
        `tree-node-${foreignDomain.responseData.fullyQualifiedName}`
      )
    ).toBeVisible();
  }
);
