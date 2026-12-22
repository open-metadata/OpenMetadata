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
 * Following a domain or subdomain from its header, and adding subdomains
 * from the Add menu: the page sends the follow / unfollow for the signed-in
 * user and the parent of a new subdomain, and lists the subdomain under it.
 * That the server stores followers and nests the subdomain is
 * DomainFollowersIT's and DomainResourceIT's job.
 */
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { Domain } from '../../../generated/entity/domains/domain';
import { DOMAINS } from '../fixtures/domains';
import { ADMIN_USER } from '../fixtures/user';
import { networkIdle } from '../network';
import { currentUrl, renderApp } from '../renderWithApp';
import { suiteTimeout } from '../timeouts';
import {
  fillDomainForm,
  openDomainDrawer,
  refOf,
  serveDomainPages,
  serveEmptySearch,
  waitForDomainHeader,
} from './domainPage';

const [PARENT] = DOMAINS;
const SUB: Domain = {
  ...DOMAINS[1],
  name: 'PW_Sub',
  displayName: 'PW Sub',
  fullyQualifiedName: `${PARENT.fullyQualifiedName}.PW_Sub`,
  parent: refOf(PARENT),
};

const followButton = () => page.getByTestId('entity-follow-button');

const followThenUnfollow = async (domain: Domain) => {
  serveEmptySearch();
  const { writes } = serveDomainPages([PARENT, SUB]);
  await renderApp(`/domain/${domain.fullyQualifiedName}`);
  await waitForDomainHeader(domain);

  await expect.element(followButton()).toHaveTextContent('Follow');

  await userEvent.click(followButton());

  await expect.element(followButton()).toHaveTextContent('Unfollow');

  await userEvent.click(followButton());

  await expect.element(followButton()).not.toHaveTextContent('Unfollow');

  await networkIdle();

  expect(writes).toEqual([
    {
      method: 'PUT',
      path: `/api/v1/domains/${domain.id}/followers`,
      body: ADMIN_USER.id,
    },
    {
      method: 'DELETE',
      path: `/api/v1/domains/${domain.id}/followers/${ADMIN_USER.id}`,
      body: undefined,
    },
  ]);
};

const addSubDomain = async (name: string) => {
  await userEvent.click(page.getByTestId('domain-details-add-button'));
  await userEvent.click(page.getByRole('menuitem', { name: 'Sub Domains' }));
  await openDomainDrawer('Add Sub Domain');
  await fillDomainForm(name);
  await userEvent.click(page.getByTestId('save-btn'));

  await expect
    .element(page.getByTestId('add-domain-form'))
    .not.toBeInTheDocument();
};

describe('Domain follow and subdomains', suiteTimeout(150_000), () => {
  test('a domain is followed and unfollowed for the signed-in user', async () => {
    await followThenUnfollow(PARENT);
  });

  test('a subdomain is followed and unfollowed for the signed-in user', async () => {
    await followThenUnfollow(SUB);
  });

  test('a subdomain added under a subdomain is created under it and listed there', async () => {
    serveEmptySearch();
    const { writes } = serveDomainPages([PARENT, SUB]);
    await renderApp(`/domain/${SUB.fullyQualifiedName}`);
    await waitForDomainHeader(SUB);

    await addSubDomain('PW_Nested');

    expect(writes).toEqual([
      expect.objectContaining({
        method: 'POST',
        path: '/api/v1/domains',
        body: expect.objectContaining({
          name: 'PW_Nested',
          parent: SUB.fullyQualifiedName,
          domainType: 'Aggregate',
        }),
      }),
    ]);

    const card = page.getByTestId('PW_Nested');

    await expect.element(card).toBeVisible();

    await userEvent.click(card);

    await waitForDomainHeader({ ...SUB, name: 'PW_Nested' });

    expect(decodeURIComponent(currentUrl())).toContain(
      `/domain/${SUB.fullyQualifiedName}.PW_Nested`
    );
  });
});
