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
 * playwright/e2e/Features/Permissions/GlossaryPermissions.spec.ts: which
 * controls the glossary page shows a user whose role grants exactly these
 * operations (plus the View-All rule every PW role carries). That the server
 * enforces the rule, or inherits it from a team's role, is
 * PolicyEnforcementIT's and TeamResourceIT's job.
 */
import { describe, expect, test } from 'vitest';
import { Locator, page, userEvent } from 'vitest/browser';
import { Operation } from '../../../generated/entity/policies/policy';
import { User } from '../../../generated/entity/teams/user';
import { queryClient } from '../../../queryClient';
import { uid } from '../fixtures/entities';
import { Persona, servePersona } from '../fixtures/personas';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import { glossaryOf, serveGlossaryPage } from './glossaryPage';

const GLOSSARY = glossaryOf('PW_Permission_Glossary', 41);

const USER: User = {
  id: uid('0a8f0c1e', 41),
  name: 'pw_glossary_user',
  displayName: 'PW Glossary User',
  fullyQualifiedName: 'pw_glossary_user',
  email: 'pw_glossary_user@open-metadata.org',
  isAdmin: false,
  isBot: false,
  teams: [],
  roles: [{ id: uid('0a8f0c1e', 42), type: 'role', name: 'PW_Glossary_Role' }],
};

const EVERY_OPERATION = [
  Operation.EditDescription,
  Operation.EditOwners,
  Operation.EditTags,
  Operation.Delete,
  Operation.EditDisplayName,
  Operation.Create,
  Operation.EditReviewers,
];

const allowing = (operations: Operation[], user = USER): Persona => ({
  user,
  allowed: [Operation.ViewAll, ...operations],
});

const openGlossary = async (persona: Persona) => {
  queryClient.clear();
  servePersona(persona);
  serveGlossaryPage([{ glossary: GLOSSARY, terms: [{ name: 'PW_Term' }] }]);
  await renderApp(`/glossary/${GLOSSARY.fullyQualifiedName}`, persona.user);

  await expect
    .element(page.getByTestId('entity-header-display-name'), {
      timeout: scaled(60_000),
    })
    .toHaveTextContent(GLOSSARY.name);
  await expect
    .element(page.getByTestId('glossary-terms-table'))
    .toHaveTextContent('PW_Term');

  await networkIdle();
};

const editDescription = () => page.getByTestId('edit-description');
const addOwner = () => page.getByTestId('add-owner');
const addTag = () => page.getByTestId('tags-container').getByTestId('add-tag');
const addReviewer = () => page.getByTestId('Add');
const addGlossary = () => page.getByTestId('add-glossary');
const manageButton = () => page.getByTestId('manage-button');

const absent = (...controls: Locator[]) =>
  expect(controls.map((control) => control.elements().length)).toEqual(
    controls.map(() => 0)
  );

const openManageMenu = async () => {
  await userEvent.click(manageButton());

  await expect.element(page.getByRole('menu')).toBeVisible();
};

describe('Glossary permissions', suiteTimeout(150_000), () => {
  test('a user allowed every glossary operation gets every edit control', async () => {
    await openGlossary(allowing(EVERY_OPERATION));

    for (const control of [
      editDescription(),
      addOwner(),
      addTag(),
      addReviewer(),
      addGlossary(),
    ]) {
      await expect.element(control).toBeVisible();
    }

    await openManageMenu();

    await expect.element(page.getByTestId('delete-button')).toBeVisible();
    await expect.element(page.getByTestId('rename-button')).toBeVisible();
  });

  test('a user denied every glossary operation gets no edit control', async () => {
    await openGlossary({ ...allowing([]), denied: EVERY_OPERATION });

    absent(
      editDescription(),
      addOwner(),
      addTag(),
      addReviewer(),
      addGlossary(),
      manageButton()
    );
  });

  test.each([
    [Operation.EditDescription, editDescription],
    [Operation.EditOwners, addOwner],
    [Operation.EditTags, addTag],
    [Operation.Create, addGlossary],
  ])('%s alone shows only its control', async (operation, control) => {
    await openGlossary(allowing([operation]));

    await expect.element(control()).toBeVisible();

    absent(
      ...[editDescription, addOwner, addTag, addReviewer, addGlossary]
        .filter((other) => other !== control)
        .map((other) => other())
    );
  });

  test('Delete alone offers delete but not rename', async () => {
    await openGlossary(allowing([Operation.Delete]));

    await openManageMenu();

    await expect.element(page.getByTestId('delete-button')).toBeVisible();

    absent(page.getByTestId('rename-button'));
  });

  test('ViewBasic alone shows the glossary read-only', async () => {
    await openGlossary({ user: USER, allowed: [Operation.ViewBasic] });

    absent(
      editDescription(),
      addOwner(),
      addTag(),
      addReviewer(),
      addGlossary(),
      manageButton()
    );
  });

  test('a member whose team role grants description and owner edits gets those controls', async () => {
    // The server resolves the team's default role into the permissions it
    // answers; the page only sees those.
    const member: User = {
      ...USER,
      roles: [],
      teams: [
        { id: uid('0a8f0c1e', 43), type: 'team', name: 'PW_Glossary_Team' },
      ],
    };
    await openGlossary(
      allowing([Operation.EditDescription, Operation.EditOwners], member)
    );

    await expect.element(editDescription()).toBeVisible();
    await expect.element(addOwner()).toBeVisible();

    absent(addTag(), addReviewer(), addGlossary(), manageButton());
  });
});
