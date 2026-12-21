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
 * playwright/e2e/Features/Glossary/GlossaryNavigation, GlossaryVoting,
 * GlossaryRemoveOperations and GlossaryDisplayNameEdit specs: tabs,
 * breadcrumbs and deep links, the empty glossary, votes, adding and removing
 * owners, reviewers and tags, and a display-name-only rename.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { cleanup } from 'vitest-browser-react';
import { page, userEvent } from 'vitest/browser';
import { Glossary } from '../../../generated/entity/data/glossary';
import {
  EntityStatus,
  GlossaryTerm,
} from '../../../generated/entity/data/glossaryTerm';
import {
  openOwnerPicker,
  servePickers,
  toggleTag,
  USERS,
  usersPanel,
} from '../entity-matrix/entityMatrix';
import { uid } from '../fixtures/entities';
import { EntityServer, serveEntity } from '../fixtures/entityPage';
import { PERSONAL_DATA_PERSONAL } from '../fixtures/tags';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { currentUrl, renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import { glossaryOf, serveGlossaryPage, waitForTerms } from './glossaryPage';

const GLOSSARY = glossaryOf('PW_Basic_Glossary', 101);
const TERM_FQN = `${GLOSSARY.fullyQualifiedName}.PW_Basic_Term`;
const TERM: GlossaryTerm = {
  id: uid('7c2e3fb1', 1),
  name: 'PW_Basic_Term',
  displayName: 'PW_Basic_Term',
  fullyQualifiedName: TERM_FQN,
  description: 'Term PW_Basic_Term',
  entityStatus: EntityStatus.Approved,
  glossary: {
    id: GLOSSARY.id,
    type: 'glossary',
    name: GLOSSARY.name,
    fullyQualifiedName: GLOSSARY.fullyQualifiedName,
  },
  childrenCount: 1,
};

const serve = () => {
  servePickers();
  worker.use(
    http.get('/api/v1/system/settings/glossarySettings', () =>
      HttpResponse.json({ config_type: 'glossarySettings', config_value: {} })
    ),
    http.put('/api/v1/glossaryTerms/:id/tags/validate', () =>
      HttpResponse.json({
        status: 'success',
        numberOfRowsProcessed: 0,
        numberOfRowsPassed: 0,
        numberOfRowsFailed: 0,
      })
    )
  );
  serveGlossaryPage([
    {
      glossary: GLOSSARY,
      terms: [{ name: 'PW_Basic_Term', children: [{ name: 'PW_Nested' }] }],
    },
  ]);
};

/** The glossary page; the list holds the glossary as stored, so edits show. */
const openGlossary = async (glossary: Glossary = GLOSSARY) => {
  serve();
  const server = serveEntity('glossaries', glossary);
  worker.use(
    http.get('/api/v1/glossaries', () =>
      HttpResponse.json({ data: [server.current()], paging: { total: 1 } })
    )
  );
  await renderApp(`/glossary/${GLOSSARY.fullyQualifiedName}`);
  await waitForTerms('PW_Basic_Term');

  return server;
};

const openTerm = async (term: GlossaryTerm = TERM, url = TERM_FQN) => {
  serve();
  const server = serveEntity('glossaryTerms', term);
  await renderApp(`/glossary/${url}`);

  await expect
    .element(page.getByTestId('entity-header-display-name'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();

  await networkIdle();

  return server;
};

const selectedTab = (id: string) =>
  page.getByRole('tab', { selected: true }).getByTestId(id);

const voteThrough = async (
  server: Pick<EntityServer<unknown>, 'votes'>,
  reload: () => Promise<void>
) => {
  const up = page.getByTestId('up-vote-btn');
  const down = page.getByTestId('down-vote-btn');
  await userEvent.click(up);

  await expect.element(up).toHaveAttribute('data-active', 'true');

  await reload();

  await expect
    .element(page.getByTestId('up-vote-btn'))
    .toHaveAttribute('data-active', 'true');

  await userEvent.click(page.getByTestId('down-vote-btn'));

  await expect.element(down).toHaveAttribute('data-active', 'true');
  await expect.element(up).not.toHaveAttribute('data-active');

  await userEvent.click(down);

  await expect.element(down).not.toHaveAttribute('data-active');
  await expect
    .poll(() => server.votes.map((v) => v.updatedVoteType))
    .toEqual(['votedUp', 'votedDown', 'unVoted']);
};

const addThenRemoveUser = async (
  trigger: string,
  shown: () => ReturnType<typeof page.getByTestId>
) => {
  await openOwnerPicker('Users', trigger);
  await userEvent.fill(
    page.getByTestId('owner-select-users-search-bar'),
    USERS[0].displayName
  );
  await userEvent.click(
    page.getByTestId('owner-option').filter({ hasText: USERS[0].displayName })
  );

  if (trigger !== 'add-owner') {
    // The reviewer picker previews picks as tags named by the user's name.
    await expect
      .element(
        page.getByRole('row', {
          name: USERS[0].displayName,
          exact: true,
        })
      )
      .toBeVisible();
  }

  await userEvent.click(usersPanel().getByTestId('selectable-list-update-btn'));

  await expect.element(shown()).toBeVisible();
  await expect.element(usersPanel()).not.toBeInTheDocument();

  const edit = trigger === 'add-owner' ? 'edit-owner' : 'edit-reviewer-button';
  await openOwnerPicker('Users', edit);
  await userEvent.click(usersPanel().getByTestId('clear-all-button'));
  await userEvent.click(usersPanel().getByTestId('selectable-list-update-btn'));

  await expect.element(shown()).not.toBeInTheDocument();
  await expect.element(usersPanel()).not.toBeInTheDocument();
};

describe('Glossary navigation', suiteTimeout(200_000), () => {
  test('a glossary’s tabs switch between Terms and Activity Feeds', async () => {
    await openGlossary();
    await userEvent.click(page.getByTestId('activity_feed'));

    await expect.element(selectedTab('activity_feed')).toBeVisible();

    await userEvent.click(page.getByTestId('terms'));

    await expect.element(selectedTab('terms')).toBeVisible();
  });

  test('a term’s tabs switch between Overview, Assets and Activity Feeds', async () => {
    await openTerm();

    await expect
      .element(page.getByTestId('asset-description-container'))
      .toBeVisible();

    await userEvent.click(page.getByTestId('assets'));

    await expect.element(selectedTab('assets')).toBeVisible();

    await userEvent.click(page.getByRole('tab', { name: /Activity Feeds/i }));

    await expect
      .element(page.getByRole('tab', { name: /Activity Feeds/i }))
      .toHaveAttribute('aria-selected', 'true');

    await userEvent.click(page.getByTestId('overview'));

    await expect
      .element(page.getByTestId('asset-description-container'))
      .toBeVisible();
  });

  test('a nested term opens from its deep link, and its breadcrumb leads back', async () => {
    await openTerm(
      {
        ...TERM,
        id: uid('7c2e3fb1', 2),
        name: 'PW_Nested',
        displayName: 'PW_Nested',
        fullyQualifiedName: `${TERM_FQN}.PW_Nested`,
        childrenCount: 0,
      },
      `${TERM_FQN}.PW_Nested`
    );
    const breadcrumb = page.getByTestId('breadcrumb');

    await expect
      .element(page.getByTestId('entity-header-display-name'))
      .toHaveTextContent('PW_Nested');
    await expect.element(breadcrumb).toHaveTextContent(GLOSSARY.name);

    await userEvent.click(breadcrumb.getByRole('link', { name: 'Glossaries' }));

    await expect.element(page.getByTestId('terms')).toBeVisible();
    await expect.poll(currentUrl).toMatch(/^\/glossary/);
  });

  test('a glossary without terms offers to add the first one', async () => {
    servePickers();
    serveGlossaryPage([{ glossary: GLOSSARY, terms: [] }]);
    await renderApp(`/glossary/${GLOSSARY.fullyQualifiedName}`);

    await expect
      .element(page.getByTestId('create-error-placeholder-Glossary Term'), {
        timeout: scaled(60_000),
      })
      .toBeVisible();
    await expect
      .element(page.getByTestId('add-new-tag-button-header'))
      .toBeVisible();
  });
});

describe('Glossary votes and edits', suiteTimeout(200_000), () => {
  test('a glossary is up-voted, down-voted and un-voted, and the vote survives a reload', async () => {
    const server = await openGlossary();
    await voteThrough(server, async () => {
      await cleanup();
      await renderApp(`/glossary/${GLOSSARY.fullyQualifiedName}`);
      await waitForTerms('PW_Basic_Term');
    });
  });

  test('a term is up-voted, down-voted and un-voted', async () => {
    const server = await openTerm();
    await voteThrough(server, async () => undefined);
  });

  test('a glossary’s owner, reviewer and tag are each added then removed', async () => {
    const server = await openGlossary();
    await addThenRemoveUser('add-owner', () =>
      page
        .getByTestId('glossary-right-panel-owner-link')
        .getByTestId(USERS[0].displayName)
    );
    await addThenRemoveUser('Add', () =>
      page.getByTestId('glossary-reviewer').getByText(USERS[0].displayName)
    );
    const fqn = PERSONAL_DATA_PERSONAL.fullyQualifiedName ?? '';
    await toggleTag(page.getByTestId('tabs'), fqn, true);

    await expect.element(page.getByTestId(`tag-${fqn}`)).toBeVisible();

    await toggleTag(page.getByTestId('tabs'), fqn, false);

    await expect
      .element(page.getByTestId(`tag-${fqn}`))
      .not.toBeInTheDocument();
    await expect
      .poll(() => server.patches.flat().map((op) => op.path.split('/')[1]))
      .toEqual(expect.arrayContaining(['owners', 'reviewers', 'tags']));
    await expect.poll(() => server.current().tags ?? []).toEqual([]);

    await expect.poll(() => server.current().owners ?? []).toEqual([]);
    await expect.poll(() => server.current().reviewers ?? []).toEqual([]);
  });

  test('a term’s owner and reviewer are each added then removed', async () => {
    const server = await openTerm();
    await addThenRemoveUser('add-owner', () =>
      page
        .getByTestId('glossary-right-panel-owner-link')
        .getByTestId(USERS[0].displayName)
    );
    await addThenRemoveUser('Add', () =>
      page.getByTestId('glossary-reviewer').getByText(USERS[0].displayName)
    );

    await expect.poll(() => server.current().owners ?? []).toEqual([]);

    await expect.poll(() => server.current().reviewers ?? []).toEqual([]);
    await expect.poll(() => server.patches.length).toBe(4);
  });

  test('a term’s tag is added then removed, confirming each', async () => {
    const server = await openTerm();
    const fqn = PERSONAL_DATA_PERSONAL.fullyQualifiedName ?? '';
    await toggleTag(page.getByTestId('glossary-term'), fqn, true);
    await userEvent.click(page.getByRole('button', { name: 'Yes, confirm' }));

    await expect.element(page.getByTestId(`tag-${fqn}`)).toBeVisible();

    await toggleTag(page.getByTestId('glossary-term'), fqn, false);
    await userEvent.click(page.getByRole('button', { name: 'Yes, confirm' }));

    await expect
      .element(page.getByTestId(`tag-${fqn}`))
      .not.toBeInTheDocument();
    await expect.poll(() => server.current().tags ?? []).toEqual([]);
  });

  test('a display-name-only rename shows in the header and the left panel, and keeps the name', async () => {
    const server = await openGlossary();
    await userEvent.click(page.getByTestId('manage-button'));
    await userEvent.click(page.getByTestId('rename-button'));
    const modal = page.getByTestId('entity-name-modal');
    await userEvent.fill(
      modal.getByTestId('displayName'),
      'PW Renamed Glossary'
    );
    await userEvent.click(modal.getByTestId('save-button'));

    await expect
      .element(page.getByTestId('entity-header-display-name'))
      .toHaveTextContent('PW Renamed Glossary');
    await expect
      .element(page.getByTestId('glossary-left-panel'))
      .toHaveTextContent('PW Renamed Glossary');

    expect(server.current()).toEqual(
      expect.objectContaining({
        name: GLOSSARY.name,
        displayName: 'PW Renamed Glossary',
      })
    );
  });
});
