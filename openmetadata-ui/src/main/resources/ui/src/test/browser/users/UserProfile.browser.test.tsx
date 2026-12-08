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
import { ToastProvider, toastQueue } from '@openmetadata/ui-core-components';
import { http, HttpResponse } from 'msw';
import { ReactNode } from 'react';
import { afterEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { UserProfileIcon } from '../../../components/Settings/Users/UserProfileIcon/UserProfileIcon.component';
import { PersonalAccessToken } from '../../../generated/auth/personalAccessToken';
import {
  Conversation,
  ConversationSource,
} from '../../../generated/entity/feed/conversation';
import { User } from '../../../generated/entity/teams/user';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import { customFormatDateTime } from '../../../utils/date-time/DateTimeUtils';
// Registers the `getByCSS` locator.
import '../entity-matrix/entityMatrix';
import {
  ADMIN,
  DATA_CONSUMER,
  DATA_STEWARD,
  Persona,
  servePersona,
} from '../fixtures/personas';
import { person, serveUsers } from '../fixtures/users';
import { worker } from '../msw';
import { currentUrl, renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

afterEach(() => {
  toastQueue.visibleToasts.forEach(({ key }) => toastQueue.close(key));
});

/**
 * Opens `user`'s profile signed in as `persona`. With `fromList`, it is opened
 * from the Users list, so a page that goes back in history after an action
 * lands on the list rather than leaving the app.
 */
const mountProfile = async (
  user: User,
  persona: Persona = ADMIN,
  { fromList = false }: { fromList?: boolean } = {}
) => {
  servePersona(persona);
  const server = serveUsers([user, persona.user]);
  const wrap = (app: ReactNode) => (
    <>
      <ToastProvider />
      {app}
    </>
  );
  if (fromList) {
    await renderApp('/settings/members/users', persona.user, { wrap });
    await userEvent.click(page.getByTestId(user.name));
  } else {
    await renderApp(`/users/${user.name}`, persona.user, { wrap });
  }

  await expect
    .element(page.getByTestId('user-display-name'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();

  return server;
};

const openManageMenu = () =>
  userEvent.click(page.getByTestId('user-profile-manage-btn'));

describe('User profile', suiteTimeout(150_000), () => {
  test.each([
    ['an admin', ADMIN],
    ['a data consumer', DATA_CONSUMER],
    ['a data steward', DATA_STEWARD],
  ])('%s edits their own display name', async (_, persona) => {
    const server = await mountProfile(persona.user, persona);
    await openManageMenu();
    await userEvent.click(page.getByTestId('edit-displayname'));
    const modal = page.getByTestId('profile-edit-modal');

    await expect.element(modal).toBeVisible();

    await userEvent.fill(page.getByTestId('displayName-input'), 'PW Edited');
    await userEvent.click(modal.getByRole('button', { name: 'Save' }));

    await expect.element(modal).not.toBeInTheDocument();
    await expect
      .element(page.getByTestId('user-display-name'))
      .toHaveTextContent('PW Edited');

    expect(server.current(persona.user.name)?.displayName).toBe('PW Edited');
  });

  test('an admin soft deletes, restores and hard deletes a user from the profile', async () => {
    const user = person(1);
    const server = await mountProfile(user, ADMIN, { fromList: true });

    await expect.element(page.getByTestId('edit-teams-button')).toBeVisible();

    await openManageMenu();
    await userEvent.click(page.getByRole('dialog').getByText('Delete Profile'));

    await expect.element(page.getByTestId('delete-modal')).toBeVisible();

    await userEvent.click(page.getByTestId('confirm-button'));

    await expect
      .element(page.getByTestId('deleted-badge'))
      .toHaveTextContent('Deleted');
    await expect
      .element(page.getByTestId('edit-teams-button'))
      .not.toBeInTheDocument();

    await openManageMenu();
    await userEvent.click(page.getByText('Restore', { exact: true }));
    const restore = page.getByTestId('restore-user-modal');

    await expect
      .element(page.getByTestId('restore-modal-body'))
      .toHaveTextContent(
        `Are you sure you want to restore ${user.displayName}?`
      );

    await userEvent.click(restore.getByRole('button', { name: 'Restore' }));

    await expect
      .element(page.getByText('User restored successfully'))
      .toBeVisible();
    await expect.element(page.getByTestId('edit-teams-button')).toBeVisible();

    await openManageMenu();
    await userEvent.click(page.getByRole('dialog').getByText('Delete Profile'));
    await userEvent.click(page.getByTestId('hard-delete'));
    await userEvent.click(page.getByTestId('confirm-button'));

    // The soft delete's toast may still show, so wait on the request itself.
    await expect
      .poll(() => server.deletes)
      .toEqual([
        { name: user.name, query: '?hardDelete=false&recursive=true' },
        { name: user.name, query: '?hardDelete=true&recursive=true' },
      ]);
    expect(server.restores).toEqual([user.name]);
  });
});

/**
 * The personal access token endpoints: list the caller's tokens, create one
 * that expires `JWTTokenExpiry` days from now, and revoke them all.
 */
const serveAccessTokens = (user: User) => {
  let tokens: PersonalAccessToken[] = [];
  const created: (string | undefined)[] = [];
  let revoked = 0;
  worker.use(
    http.get('/api/v1/users/security/token', () =>
      HttpResponse.json({ data: tokens })
    ),
    http.put('/api/v1/users/security/token', async ({ request }) => {
      const { JWTTokenExpiry } = (await request.json()) as {
        JWTTokenExpiry?: string;
      };
      created.push(JWTTokenExpiry);
      const token: PersonalAccessToken = {
        token: `pw-token-${created.length}`,
        jwtToken: 'pw.jwt.token',
        userId: user.id,
        tokenName: 'PW token',
        // The server's expiry: now plus that many days.
        expiryDate: Date.now() + Number(JWTTokenExpiry) * 86_400_000,
      };
      tokens = [token];

      return HttpResponse.json(token);
    }),
    http.put('/api/v1/users/security/token/revoke', () => {
      revoked += 1;
      tokens = [];

      return HttpResponse.json([]);
    })
  );

  return {
    created,
    revoked: () => revoked,
    stored: () => tokens.at(0),
  };
};

describe('User profile › access token', suiteTimeout(150_000), () => {
  test.each([
    ['a data consumer', DATA_CONSUMER],
    ['a data steward', DATA_STEWARD],
  ])(
    '%s creates a token for each expiry, sees its date, and revokes it',
    async (_, persona) => {
      const tokens = serveAccessTokens(persona.user);
      await mountProfile(persona.user, persona);
      await userEvent.click(page.getByTestId('access-token'));

      await expect.element(page.getByTestId('no-token')).toBeVisible();

      await userEvent.click(
        page.getByCSS('[data-testid="auth-mechanism"] > span')
      );

      for (const [i, days] of [1, 7, 30, 60, 90].entries()) {
        await userEvent.click(page.getByTestId('token-expiry'));
        await userEvent.click(
          page.getByRole('option', {
            name: `${days} day${days > 1 ? 's' : ''}`,
            exact: true,
          })
        );
        await userEvent.click(page.getByTestId('save-edit'));

        // Read the expected date only once this token is stored; before that
        // it would format as an empty string and match any date.
        await expect.poll(() => tokens.created.length).toBe(i + 1);

        const expiryDate = tokens.stored()?.expiryDate;

        expect(expiryDate).toBeDefined();

        await expect
          .element(page.getByTestId('token-expiry'))
          .toHaveTextContent(
            `Expires on ${customFormatDateTime(
              expiryDate,
              `ccc d'th' MMMM, yyyy`
            )}`
          );

        await userEvent.click(
          page.getByTestId('center-panel').getByTestId('revoke-button')
        );

        await expect
          .element(page.getByTestId('body-text'))
          .toHaveTextContent(
            'Are you sure you want to revoke access for Personal Access Token?'
          );

        await userEvent.click(page.getByTestId('save-button'));

        await expect
          .element(page.getByTestId('revoke-button'))
          .not.toBeInTheDocument();
        expect(tokens.revoked()).toBe(i + 1);
      }

      expect(tokens.created).toEqual(['1', '7', '30', '60', '90']);
    }
  );
});

const personaRef = (n: number) => ({
  id: `0a8f0c1e-0000-4000-8000-0000000007${String(n).padStart(2, '0')}`,
  type: 'persona',
  name: `pw_persona_${n}`,
  fullyQualifiedName: `pw_persona_${n}`,
  displayName: `PW Persona ${n}`,
});
const PERSONAS = [personaRef(1), personaRef(2)];
// Named so that alphabetical order differs from creation order.
const MANY_PERSONAS = [
  { ...personaRef(3), displayName: 'Delta Persona' },
  { ...personaRef(4), displayName: 'Alpha Persona' },
  { ...personaRef(5), displayName: 'Charlie Persona' },
  { ...personaRef(6), displayName: 'Bravo Persona' },
];

/** An admin signed in on their own profile, holding `personas`. */
/**
 * Signs `user` (an admin) in and opens their own profile, or `viewing`'s
 * profile when given.
 */
const mountOwnAdminProfile = async (
  overrides: Partial<User> = {},
  viewing?: User
) => {
  const user: User = { ...ADMIN.user, ...overrides };
  servePersona({ ...ADMIN, user });
  const server = serveUsers(viewing ? [user, viewing] : [user], {
    personas: PERSONAS,
  });
  // Signing in selects the default persona (AuthProvider), outside renderApp.
  useApplicationStore.setState({ selectedPersona: user.defaultPersona });
  // The navbar's profile dropdown lives in AppContainer, outside the router.
  await renderApp(`/users/${(viewing ?? user).name}`, user, {
    wrap: (app) => (
      <>
        <ToastProvider />
        <UserProfileIcon />
        {app}
      </>
    ),
  });

  await expect
    .element(page.getByTestId('persona-details-card'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();

  return { server, user };
};

/**
 * Removing a chip refocuses the field, which can reopen its list over Save
 * after any check for it has run; keyboard activation is not blocked by it,
 * and moving focus to Save closes the list.
 */
const pressSave = async (testId: string) => {
  (page.getByTestId(testId).element() as HTMLElement).focus();
  await userEvent.keyboard('{Enter}');
};

const closeOpenListbox = async () => {
  if (page.getByRole('listbox').query()) {
    await userEvent.keyboard('{Escape}');

    await expect.element(page.getByRole('listbox')).not.toBeInTheDocument();
  }
};

describe('User profile › personas', suiteTimeout(150_000), () => {
  test('links each persona to its page, and removing them all leaves none', async () => {
    const { server, user } = await mountOwnAdminProfile({ personas: PERSONAS });
    const card = page.getByTestId('persona-details-card');

    await expect
      .element(card.getByRole('link', { name: PERSONAS[0].displayName }))
      .toHaveAttribute(
        'href',
        `/settings/persona/${PERSONAS[0].fullyQualifiedName}`
      );

    await userEvent.click(card.getByTestId('edit-user-persona'));
    const select = page.getByTestId('persona-select-list');

    await expect.element(select).toBeVisible();

    for (const persona of PERSONAS) {
      // An open list hides the chips from the accessibility tree, and removing
      // a chip can reopen it; close it only when it is open, since Escape on
      // a closed list closes the whole editor.
      await closeOpenListbox();
      await userEvent.click(
        select
          .getByTestId('autocomplete-selected-item')
          .filter({ hasText: persona.displayName })
          .getByRole('button')
      );
    }
    await pressSave('user-profile-persona-edit-save');

    await expect.element(card.getByText('No persona assigned')).toBeVisible();
    await expect
      .poll(() => server.current(user.name)?.personas ?? [])
      .toEqual([]);
  });

  test('sets a default persona, links it to its page, then removes it', async () => {
    const { server, user } = await mountOwnAdminProfile({ personas: PERSONAS });
    await userEvent.click(page.getByTestId('default-edit-user-persona'));

    await expect
      .element(page.getByTestId('default-persona-select-list'))
      .toBeVisible();

    await userEvent.click(
      page.getByRole('option', { name: PERSONAS[0].displayName })
    );
    await userEvent.click(
      page.getByTestId('user-profile-default-persona-edit-save')
    );

    await expect
      .element(
        page.getByText(
          `Your Default Persona changed to ${PERSONAS[0].displayName}`
        )
      )
      .toBeVisible();

    const chip = page.getByTestId('default-persona-chip');

    await expect
      .element(chip.getByRole('link'))
      .toHaveAttribute(
        'href',
        `/settings/persona/${PERSONAS[0].fullyQualifiedName}`
      );
    expect(server.current(user.name)?.defaultPersona?.id).toBe(PERSONAS[0].id);

    toastQueue.visibleToasts.forEach(({ key }) => toastQueue.close(key));
    await userEvent.click(page.getByTestId('default-edit-user-persona'));
    await userEvent.click(
      page
        .getByTestId('default-persona-select-list')
        .getByTestId('autocomplete-selected-item')
        .getByRole('button')
    );
    await pressSave('user-profile-default-persona-edit-save');

    await expect.element(page.getByText('No default persona')).toBeVisible();
    await expect
      .poll(() => server.current(user.name)?.defaultPersona)
      .toBeUndefined();
    // Removing the default persona confirms nothing with a toast.
    expect(toastQueue.visibleToasts).toEqual([]);
  });
});

const openProfileDropdown = async () => {
  await userEvent.click(page.getByTestId('dropdown-profile'));

  await expect.element(page.getByText('Switch Persona')).toBeVisible();
};

const personaLabels = () =>
  [...document.querySelectorAll('[data-testid="persona-label"]')].map(
    (label) => label.querySelector('.default-persona-container')?.textContent
  );

describe('Navbar › profile dropdown personas', suiteTimeout(150_000), () => {
  test('lists the default persona first, the rest alphabetically, and shows more on demand', async () => {
    await mountOwnAdminProfile({
      personas: MANY_PERSONAS,
      defaultPersona: MANY_PERSONAS[0],
    });
    await openProfileDropdown();

    await expect.poll(personaLabels).toHaveLength(2);

    await userEvent.click(page.getByText(/\d+ More/));

    await expect
      .poll(personaLabels)
      .toEqual([
        expect.stringContaining('Delta Persona'),
        expect.stringContaining('Alpha Persona'),
        expect.stringContaining('Bravo Persona'),
        expect.stringContaining('Charlie Persona'),
      ]);

    const labels = page.getByTestId('persona-label');

    await expect
      .element(
        labels
          .filter({ hasText: 'Delta Persona' })
          .getByTestId('default-persona-tag')
      )
      .toBeVisible();
    await expect
      .element(
        labels
          .filter({ hasText: 'Delta Persona' })
          .getByText('Selected', { exact: true })
      )
      .toBeVisible();
    await expect
      .element(
        labels
          .filter({ hasText: 'Alpha Persona' })
          .getByTestId('default-persona-tag')
      )
      .not.toBeInTheDocument();
  });

  test('switching persona marks the new one selected', async () => {
    await mountOwnAdminProfile({
      personas: PERSONAS,
      defaultPersona: PERSONAS[0],
    });
    await openProfileDropdown();
    await userEvent.click(
      page
        .getByTestId('persona-label')
        .filter({ hasText: PERSONAS[1].displayName })
    );

    await expect
      .poll(() => useApplicationStore.getState().selectedPersona?.id)
      .toBe(PERSONAS[1].id);

    await openProfileDropdown();

    const selected = page
      .getByTestId('persona-label')
      .filter({ has: page.getByText('Selected', { exact: true }) });

    await expect.element(selected).toHaveTextContent(PERSONAS[1].displayName);
  });

  test('closes after the user name takes you to your profile', async () => {
    // Start on someone else's profile, so going to your own is a navigation.
    await mountOwnAdminProfile({}, person(1));

    expect(currentUrl()).toBe(`/users/${person(1).name}`);

    await openProfileDropdown();
    await userEvent.click(page.getByTestId('user-name'));

    await expect.poll(currentUrl).toBe(`/users/${ADMIN.user.name}`);
    await expect
      .element(page.getByTestId('user-display-name'))
      .toHaveTextContent(ADMIN.user.name);
    await expect
      .element(page.getByText('Switch Persona'))
      .not.toBeInTheDocument();
  });

  test('a default persona changed on the profile becomes the selected default in the dropdown, and removing it leaves none', async () => {
    const { server, user } = await mountOwnAdminProfile({
      personas: PERSONAS,
      defaultPersona: PERSONAS[0],
    });
    const labels = page.getByTestId('persona-label');
    const label = (persona: (typeof PERSONAS)[number]) =>
      labels.filter({ hasText: persona.displayName });
    // Signing in again (the Playwright test reloads the home page) selects
    // the stored default persona; AuthProvider does that outside renderApp.
    const signInAgain = () =>
      useApplicationStore.setState({
        selectedPersona: server.current(user.name)?.defaultPersona,
      });
    const saveDefaultPersona = () =>
      pressSave('user-profile-default-persona-edit-save');

    await userEvent.click(page.getByTestId('default-edit-user-persona'));
    const select = page.getByTestId('default-persona-select-list');
    await userEvent.click(
      select.getByTestId('autocomplete-selected-item').getByRole('button')
    );
    await userEvent.click(select.getByRole('combobox'));
    await userEvent.click(
      page.getByRole('option', { name: PERSONAS[1].displayName })
    );
    await saveDefaultPersona();

    await expect
      .poll(() => server.current(user.name)?.defaultPersona?.id)
      .toBe(PERSONAS[1].id);

    signInAgain();
    await openProfileDropdown();

    await expect
      .poll(personaLabels)
      .toEqual([
        expect.stringContaining(PERSONAS[1].displayName),
        expect.stringContaining(PERSONAS[0].displayName),
      ]);
    await expect
      .element(label(PERSONAS[1]).getByTestId('default-persona-tag'))
      .toBeVisible();
    await expect
      .element(label(PERSONAS[1]).getByText('Selected', { exact: true }))
      .toBeVisible();
    await expect
      .element(label(PERSONAS[0]).getByTestId('default-persona-tag'))
      .not.toBeInTheDocument();

    await userEvent.keyboard('{Escape}');
    toastQueue.visibleToasts.forEach(({ key }) => toastQueue.close(key));
    await userEvent.click(page.getByTestId('default-edit-user-persona'));
    await userEvent.click(
      page
        .getByTestId('default-persona-select-list')
        .getByTestId('autocomplete-selected-item')
        .getByRole('button')
    );
    await saveDefaultPersona();

    await expect.element(page.getByText('No default persona')).toBeVisible();
    await expect
      .poll(() => server.current(user.name)?.defaultPersona)
      .toBeUndefined();

    signInAgain();
    await openProfileDropdown();

    for (const persona of PERSONAS) {
      await expect.element(label(persona)).toBeVisible();
      await expect
        .element(label(persona).getByTestId('default-persona-tag'))
        .not.toBeInTheDocument();
      await expect
        .element(label(persona).getByText('Selected', { exact: true }))
        .not.toBeInTheDocument();
    }
  });
});

describe('User profile › activity feed', suiteTimeout(150_000), () => {
  test("a feed card's author avatar opens the author's profile", async () => {
    const author = person(2);
    const viewer = {
      ...ADMIN.user,
      name: 'pw_viewer',
      fullyQualifiedName: 'pw_viewer',
    };
    const conversation: Conversation = {
      id: '0a8f0c1e-0000-4000-8000-000000000b01',
      about: '<#E::table::pw_mysql.shop.public.orders>',
      entityRef: {
        id: '0a8f0c1e-0000-4000-8000-000000000b02',
        type: 'table',
        name: 'orders',
        fullyQualifiedName: 'pw_mysql.shop.public.orders',
      },
      message: 'Initial conversation thread for mention test',
      createdAt: Date.now(),
      updatedAt: Date.now(),
      createdBy: {
        id: author.id,
        type: 'user',
        name: author.name,
        fullyQualifiedName: author.fullyQualifiedName,
        displayName: author.displayName,
      },
      replyCount: 0,
      resolved: false,
      source: ConversationSource.User,
    };
    servePersona({ ...ADMIN, user: viewer });
    serveUsers([viewer, author]);
    worker.use(
      http.get('/api/v1/conversations', () =>
        HttpResponse.json({ data: [conversation], paging: { total: 1 } })
      )
    );
    await renderApp(`/users/${viewer.name}`, viewer);

    // The feed list, not the detail panel that opens the first conversation.
    const card = page.getByCSS('#feedData [data-testid="message-container"]');

    await expect
      .element(card, { timeout: scaled(60_000) })
      .toHaveTextContent(conversation.message ?? '');

    await userEvent.hover(card.getByTestId('profile-avatar'));
    const popover = page.getByTestId('user-popover-card');

    await expect
      .element(popover.getByTestId('user-name'))
      .toHaveTextContent(author.displayName ?? '');

    await userEvent.click(popover.getByTestId('user-name'));

    await expect
      .element(page.getByTestId('user-display-name'))
      .toHaveTextContent(author.displayName ?? '');
    expect(currentUrl()).toBe(`/users/${author.name}`);
  });
});
