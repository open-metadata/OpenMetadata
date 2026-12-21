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
 * Editing a glossary and a term in place: description, owners, reviewers,
 * tags, synonyms, references and related terms each send a PATCH and show
 * the result. That the server applies the patches is GlossaryResourceIT's and
 * the GlossaryTerm*IT classes' job.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { GlossaryTerm } from '../../../generated/entity/data/glossaryTerm';
import {
  saveDescription,
  servePickers,
  setUserOwners,
  toggleTag,
  USERS,
} from '../entity-matrix/entityMatrix';
import { serveEntity } from '../fixtures/entityPage';
import { PERSONAL_DATA_PERSONAL } from '../fixtures/tags';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import { glossaryOf, serveGlossaryPage, waitForTerms } from './glossaryPage';

const GLOSSARY = glossaryOf('PW_Edit_Glossary', 61);
const TERM_FQN = `${GLOSSARY.fullyQualifiedName}.PW_Edit_Term`;

const serve = () => {
  servePickers();
  // Relation types a term can be related with: the defaults.
  worker.use(
    http.get('/api/v1/system/settings/glossarySettings', () =>
      HttpResponse.json({ config_type: 'glossarySettings', config_value: {} })
    )
  );
  serveGlossaryPage([
    {
      glossary: GLOSSARY,
      terms: [{ name: 'PW_Edit_Term' }, { name: 'PW_Related_Term' }],
    },
  ]);
};

const paths = (patches: { path: string }[][]) =>
  patches.flatMap((ops) => ops.map((op) => op.path.split('/')[1]));

describe('Editing a glossary and its terms', suiteTimeout(200_000), () => {
  test('a glossary’s description, owner, reviewer and tag are each patched and shown', async () => {
    serve();
    const server = serveEntity('glossaries', GLOSSARY);
    // The list holds the glossary as stored, so the page shows each edit.
    worker.use(
      http.get('/api/v1/glossaries', () =>
        HttpResponse.json({ data: [server.current()], paging: { total: 1 } })
      )
    );
    await renderApp(`/glossary/${GLOSSARY.fullyQualifiedName}`);
    await waitForTerms('PW_Edit_Term');

    await saveDescription(
      page.getByTestId('edit-description'),
      'Demo description to be updated'
    );

    await expect
      .element(page.getByText('Demo description to be updated'))
      .toBeVisible();

    await setUserOwners([USERS[0]], false, 'add-owner');

    await expect
      .element(
        page
          .getByTestId('glossary-right-panel-owner-link')
          .getByTestId(USERS[0].displayName ?? '')
      )
      .toBeVisible();
    // The owner picker animates out; opening the reviewer picker before it is
    // gone leaves two user search bars on the page.
    await expect
      .element(page.getByTestId('owner-select-users-search-bar'))
      .not.toBeInTheDocument();

    await setUserOwners([USERS[1]], false, 'Add');

    await expect
      .element(page.getByTestId('glossary-reviewer'))
      .toHaveTextContent(USERS[1].displayName ?? '');
    await expect
      .element(page.getByTestId('owner-select-users-search-bar'))
      .not.toBeInTheDocument();

    await toggleTag(
      page.getByTestId('tabs'),
      PERSONAL_DATA_PERSONAL.fullyQualifiedName ?? '',
      true
    );

    await expect
      .element(
        page.getByTestId(`tag-${PERSONAL_DATA_PERSONAL.fullyQualifiedName}`)
      )
      .toBeVisible();

    expect(paths(server.patches)).toEqual([
      'description',
      'owners',
      'reviewers',
      'tags',
    ]);
    expect(server.current()).toEqual(
      expect.objectContaining({
        description: '<p>Demo description to be updated</p>',
        owners: [expect.objectContaining({ id: USERS[0].id })],
        reviewers: [expect.objectContaining({ id: USERS[1].id })],
        tags: [
          expect.objectContaining({
            tagFQN: PERSONAL_DATA_PERSONAL.fullyQualifiedName,
          }),
        ],
      })
    );
  });

  test('a term’s synonyms, references, related terms and tag are each patched and shown', async () => {
    serve();
    const term = (await (
      await fetch(`/api/v1/glossaryTerms/name/${TERM_FQN}`)
    ).json()) as GlossaryTerm;
    const server = serveEntity('glossaryTerms', term);
    await renderApp(`/glossary/${TERM_FQN}`);

    await expect
      .element(page.getByTestId('entity-header-display-name'), {
        timeout: scaled(60_000),
      })
      .toHaveTextContent('PW_Edit_Term');

    await networkIdle();

    await userEvent.click(page.getByTestId('synonym-add-button'));
    const synonyms = page.getByTestId('synonyms-select').getByRole('combobox');
    for (const synonym of ['PW_Syn_A', 'PW_Syn_B']) {
      await userEvent.fill(synonyms, synonym);
      await userEvent.keyboard('{Enter}');
    }
    await userEvent.click(page.getByTestId('save-synonym-btn'));

    await expect.element(page.getByTestId('PW_Syn_B')).toBeVisible();

    await userEvent.click(page.getByTestId('term-references-add-button'));
    const modal = page.getByTestId('glossary-term-references-modal');
    await userEvent.fill(modal.getByCSS('#references_0_name'), 'PW_Ref');
    await userEvent.fill(
      modal.getByCSS('#references_0_endpoint'),
      'http://example.com'
    );
    await userEvent.click(modal.getByTestId('save-btn'));

    await expect
      .element(page.getByTestId('reference-link-PW_Ref'))
      .toBeVisible();

    const related = `${GLOSSARY.fullyQualifiedName}.PW_Related_Term`;
    await userEvent.click(page.getByTestId('related-term-add-button'));
    await userEvent.click(page.getByCSS('[data-testid^="term-picker-"]'));
    // The picker lists each glossary collapsed; expanding one loads its terms.
    const root = page.getByTestId(`tree-node-${GLOSSARY.name}`);

    await expect.element(root).toBeVisible();

    // The chevron sits in the row around the node, not inside it.
    await userEvent.click(
      page.getByRole('row').filter({ has: root }).getByRole('button')
    );
    await userEvent.click(page.getByTestId(`tree-node-${related}`));
    await userEvent.keyboard('{Escape}');
    await userEvent.click(page.getByTestId('save-related-terms'));

    await expect
      .element(
        page.getByTestId('related-term-container').getByText('PW_Related_Term')
      )
      .toBeVisible();

    await toggleTag(
      page.getByTestId('glossary-term'),
      PERSONAL_DATA_PERSONAL.fullyQualifiedName ?? '',
      true
    );
    // A term's tags reach every asset it is on, so the page asks first, then
    // dry-runs the tag on those assets: none here, so nothing fails.
    const validations: unknown[] = [];
    worker.use(
      http.put(
        '/api/v1/glossaryTerms/:id/tags/validate',
        async ({ request }) => {
          validations.push(await request.json());

          return HttpResponse.json({
            status: 'success',
            numberOfRowsProcessed: 0,
            numberOfRowsPassed: 0,
            numberOfRowsFailed: 0,
          });
        }
      )
    );
    await userEvent.click(page.getByRole('button', { name: 'Yes, confirm' }));

    await expect
      .element(
        page.getByTestId(`tag-${PERSONAL_DATA_PERSONAL.fullyQualifiedName}`)
      )
      .toBeVisible();

    expect(validations).toEqual([expect.objectContaining({ dryRun: true })]);
    expect(paths(server.patches)).toEqual([
      'synonyms',
      'references',
      'relatedTerms',
      'tags',
    ]);
    expect(server.current()).toEqual(
      expect.objectContaining({
        synonyms: ['PW_Syn_A', 'PW_Syn_B'],
        references: [{ name: 'PW_Ref', endpoint: 'http://example.com' }],
      })
    );
  });
});
