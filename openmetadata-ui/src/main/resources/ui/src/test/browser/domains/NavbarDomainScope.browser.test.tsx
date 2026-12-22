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
 * The navbar domain dropdown: playwright/e2e/Features/DomainIsolation/
 * DomainDropdownIsolation.spec.ts and DomainNavFilter/PersistedDomainFilter.spec.ts.
 * A DomainOnlyAccessRole user is offered only their own domains (the server
 * lists only those too: DomainIsolationIT), an admin every domain. A pick or
 * a clear is saved on the user as `defaultDomain` before the app reloads, and
 * a fresh sign-in shows the saved pick; what the lists then hold is the
 * server's (UserResourceIT).
 */
import { http, HttpResponse } from 'msw';
import { afterEach, beforeEach, describe, expect, test, vi } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import NavBar from '../../../components/NavBar/NavBar';
import {
  DEFAULT_DOMAIN_VALUE,
  DOMAIN_ONLY_ACCESS_ROLE,
} from '../../../constants/constants';
import { Domain } from '../../../generated/entity/domains/domain';
import { User } from '../../../generated/entity/teams/user';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import { useDomainStore } from '../../../hooks/useDomainStore';
import { DOMAINS, serveDomains } from '../fixtures/domains';
import { DATA_CONSUMER } from '../fixtures/personas';
import { ADMIN_USER } from '../fixtures/user';
import { EMPTY_LIST, worker } from '../msw';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import { refOf } from './domainPage';

const [OWNED_A, OWNED_B] = DOMAINS;
const FOREIGN: Domain = {
  ...OWNED_A,
  id: '8e3f4a5b-0000-4000-8000-000000000003',
  name: 'PW_Domain_3',
  displayName: 'PW Domain 3',
  fullyQualifiedName: 'PW_Domain_3',
};
const ALL = [OWNED_A, OWNED_B, FOREIGN];

const RESTRICTED: User = {
  ...DATA_CONSUMER.user,
  roles: [
    ...(DATA_CONSUMER.user.roles ?? []),
    {
      id: '0a8f0c1e-0000-4000-8000-0000000000e3',
      type: 'role',
      name: DOMAIN_ONLY_ACCESS_ROLE,
    },
  ],
  domains: [refOf(OWNED_A), refOf(OWNED_B)],
};

const node = (key: string) => page.getByTestId(`tree-node-${key}`);

/**
 * Signs `user` in and mounts the navbar, with the dropdown's reads answered
 * from every domain. Returns the user PATCHes the navbar sends.
 */
const openNavbar = async (user: User) => {
  const patches: unknown[] = [];
  serveDomains(ALL);
  worker.use(
    http.get('/api/v1/system/search/nlq', () => HttpResponse.json(false)),
    http.get('/api/v1/system/version', () =>
      HttpResponse.json({ version: '1.12.0' })
    ),
    http.get('/api/v1/users/name/:name', () => HttpResponse.json(user)),
    http.get('/api/v1/tasks/visible', () => HttpResponse.json(EMPTY_LIST)),
    http.patch('/api/v1/users/:id', async ({ request }) => {
      const ops = (await request.json()) as {
        value: { id: string } | null;
      }[];
      patches.push(ops);
      const picked = ALL.find((d) => d.id === ops[0].value?.id);

      return HttpResponse.json({
        ...user,
        defaultDomain: picked && refOf(picked),
      });
    })
  );
  // Signing in seeds the domain store from the user, as AuthProvider does.
  useApplicationStore.getState().setCurrentUser(user);
  await renderApp('/glossary', user, { router: <NavBar /> });

  await expect
    .element(page.getByTestId('domain-dropdown'), { timeout: scaled(60_000) })
    .toBeVisible();

  await networkIdle();

  return patches;
};

const openDropdown = async () => {
  await userEvent.click(page.getByTestId('domain-dropdown'));

  await expect
    .element(page.getByTestId('domain-dropdown-search'))
    .toBeVisible();
};

describe('The navbar domain dropdown', suiteTimeout(150_000), () => {
  let reloads: ReturnType<typeof vi.spyOn>;

  beforeEach(() => {
    // A pick reloads the app (`navigate(0)`); record it instead of reloading the test.
    reloads = vi.spyOn(globalThis.history, 'go').mockImplementation(() => {});
  });

  afterEach(() => {
    reloads.mockRestore();
    useDomainStore.setState({
      activeDomain: DEFAULT_DOMAIN_VALUE,
      activeDomainEntityRef: undefined,
      userDomains: [],
      isDomainRestricted: false,
    });
  });

  test('a domain-restricted user is offered All Domains and only their own domains', async () => {
    await openNavbar(RESTRICTED);
    await openDropdown();

    await expect.element(node('All Domains')).toBeVisible();
    await expect.element(node(OWNED_A.fullyQualifiedName ?? '')).toBeVisible();
    await expect.element(node(OWNED_B.fullyQualifiedName ?? '')).toBeVisible();

    expect(node(FOREIGN.fullyQualifiedName ?? '').elements()).toHaveLength(0);
  });

  test('an admin starts on All Domains and finds every domain', async () => {
    await openNavbar(ADMIN_USER);
    await openDropdown();

    await expect
      .element(node('All Domains'))
      .toHaveAttribute('data-selected', 'true');

    for (const domain of [OWNED_A, FOREIGN]) {
      await userEvent.fill(
        page.getByTestId('domain-dropdown-search'),
        domain.name
      );

      await expect.element(node(domain.fullyQualifiedName ?? '')).toBeVisible();
    }
  });

  test('a pick is saved on the user before the app reloads', async () => {
    const patches = await openNavbar(ADMIN_USER);
    await openDropdown();
    await userEvent.click(node(OWNED_A.fullyQualifiedName ?? ''));

    await expect.poll(() => reloads.mock.calls).toEqual([[0]]);

    expect(patches).toEqual([
      [
        {
          op: 'add',
          path: '/defaultDomain',
          value: { id: OWNED_A.id, type: 'domain' },
        },
      ],
    ]);
    expect(useDomainStore.getState().activeDomain).toBe(
      OWNED_A.fullyQualifiedName
    );
  });

  test('a fresh sign-in shows the pick saved on the user', async () => {
    await openNavbar({ ...ADMIN_USER, defaultDomain: refOf(OWNED_B) });

    await expect
      .element(page.getByTestId('domain-dropdown'))
      .toHaveTextContent(OWNED_B.displayName ?? '');
  });

  test('clearing the pick saves no domain on the user before the app reloads', async () => {
    const patches = await openNavbar({
      ...ADMIN_USER,
      defaultDomain: refOf(OWNED_B),
    });
    await openDropdown();
    await userEvent.click(node('All Domains'));

    await expect.poll(() => reloads.mock.calls).toEqual([[0]]);

    expect(patches).toEqual([
      [{ op: 'add', path: '/defaultDomain', value: null }],
    ]);
    expect(useDomainStore.getState().activeDomain).toBe(DEFAULT_DOMAIN_VALUE);
  });
});
