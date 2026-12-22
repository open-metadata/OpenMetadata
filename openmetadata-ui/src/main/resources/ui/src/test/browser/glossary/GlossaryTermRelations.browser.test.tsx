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
 * playwright/e2e/Features/Glossary/GlossaryTermRelatedTerms,
 * GlossaryTermInverseRelation and GlossaryTermDetails specs: a term's related
 * terms with their relation types, synonyms and references, edited in place.
 * The relation types are the server's seeds; that the server stores the
 * inverse type on the other term is GlossaryTermRelatedTermsIT's job.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { cleanup } from 'vitest-browser-react';
import { Locator, page, userEvent } from 'vitest/browser';
import RELATION_TYPES from '../../../../../../../../../openmetadata-service/src/main/resources/json/data/ontology/relationshipTypes.json';
import {
  EntityStatus,
  GlossaryTerm,
  TermRelation,
} from '../../../generated/entity/data/glossaryTerm';
import { servePickers } from '../entity-matrix/entityMatrix';
import { uid } from '../fixtures/entities';
import { serveEntity } from '../fixtures/entityPage';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { currentUrl, renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import { glossaryOf, serveGlossaryPage } from './glossaryPage';

const GLOSSARY = glossaryOf('PW_Rel_Glossary', 111);
const NAMES = [
  'PW_Rel_A',
  'PW_Rel_B',
  'PW_Rel_C',
  'PW_Rel_D',
  ...[1, 2, 3, 4, 5, 6, 7].map((i) => `PW_Rel_More_${i}`),
];
const fqn = (name: string) => `${GLOSSARY.fullyQualifiedName}.${name}`;

/** serveGlossaryPage ids the glossary's terms in order. */
const refOf = (name: string) => ({
  id: uid('7c2e3fa0', NAMES.indexOf(name) + 1),
  type: 'glossaryTerm',
  name,
  displayName: name,
  fullyQualifiedName: fqn(name),
});

const termA = (relatedTerms: TermRelation[] = []): GlossaryTerm => ({
  ...refOf('PW_Rel_A'),
  description: 'Term PW_Rel_A',
  entityStatus: EntityStatus.Approved,
  glossary: {
    id: GLOSSARY.id,
    type: 'glossary',
    name: GLOSSARY.name,
    fullyQualifiedName: GLOSSARY.fullyQualifiedName,
  },
  childrenCount: 0,
  relatedTerms,
});

const related = (name: string, relationType = 'relatedTo'): TermRelation => ({
  relationType,
  term: refOf(name),
});

const openTerm = async (term: GlossaryTerm) => {
  servePickers();
  serveGlossaryPage([
    { glossary: GLOSSARY, terms: NAMES.map((name) => ({ name })) },
  ]);
  worker.use(
    http.get('/api/v1/relationshipTypes', () =>
      HttpResponse.json({
        data: RELATION_TYPES,
        paging: { total: RELATION_TYPES.length },
      })
    ),
    http.get('/api/v1/system/settings/glossarySettings', () =>
      HttpResponse.json({ config_type: 'glossarySettings', config_value: {} })
    )
  );
  const server = serveEntity('glossaryTerms', term);
  const mount = async () => {
    await renderApp(`/glossary/${term.fullyQualifiedName}`);

    await expect
      .element(page.getByTestId('entity-header-display-name'), {
        timeout: scaled(60_000),
      })
      .toHaveTextContent(term.name);

    await networkIdle();
  };
  await mount();

  return {
    server,
    reload: async () => {
      await cleanup();
      await mount();
    },
  };
};

const container = () => page.getByTestId('related-term-container');
const rows = () => page.getByCSS('[data-testid^="relation-row-"]');
const shown = (name: string) => container().getByTestId(name);
const typeShown = (label: string) =>
  container().getByText(label, { exact: true });

const editRelations = () =>
  userEvent.click(container().getByTestId('edit-button'));

/** Picks `name` in `row`'s term picker, through the glossary's tree. */
const pickTerm = async (row: Locator, name: string) => {
  await userEvent.click(row.getByCSS('[data-testid^="term-picker-"]'));
  const root = page.getByTestId(`tree-node-${GLOSSARY.name}`);
  const target = page.getByTestId(`tree-node-${fqn(name)}`);
  if (!target.query()) {
    await expect.element(root).toBeVisible();

    // The chevron sits in the row around the node, not inside it.
    await userEvent.click(
      page.getByRole('row').filter({ has: root }).getByRole('button')
    );
  }
  await userEvent.click(target);
  await userEvent.keyboard('{Escape}');

  await expect.element(target).not.toBeInTheDocument();
};

const pickType = async (row: Locator, label: string) => {
  const trigger = row.getByCSS('button[aria-haspopup="listbox"]');
  await userEvent.click(trigger);
  await userEvent.click(page.getByRole('option', { name: label, exact: true }));

  await expect.element(trigger).toHaveTextContent(label);
};

const addRow = async () => {
  const before = rows().elements().length;
  await userEvent.click(page.getByTestId('add-row-button'));

  await expect.poll(() => rows().elements().length).toBe(before + 1);

  return rows().nth(before);
};

const save = async () => {
  await userEvent.click(page.getByTestId('save-related-terms'));

  await expect
    .element(page.getByTestId('save-related-terms'))
    .not.toBeInTheDocument();
};

const stored = (term: GlossaryTerm) =>
  (term.relatedTerms ?? [])
    .map((r) => `${r.relationType}:${r.term.name}`)
    .sort();

describe('A term’s related terms', suiteTimeout(200_000), () => {
  test('two terms added in one save are both sent and shown', async () => {
    const { server } = await openTerm(termA());
    await userEvent.click(page.getByTestId('related-term-add-button'));
    await pickTerm(rows().first(), 'PW_Rel_B');
    await pickTerm(await addRow(), 'PW_Rel_C');
    await save();

    await expect.element(shown('PW_Rel_B')).toBeVisible();
    await expect.element(shown('PW_Rel_C')).toBeVisible();
    await expect
      .poll(() => stored(server.current()))
      .toEqual(['relatedTo:PW_Rel_B', 'relatedTo:PW_Rel_C']);
  });

  test('a relation’s type is changed', async () => {
    const { server } = await openTerm(termA([related('PW_Rel_B')]));

    await expect.element(typeShown('Related To')).toBeVisible();

    await editRelations();
    await pickType(rows().first(), 'See Also');
    await save();

    await expect.element(typeShown('See Also')).toBeVisible();
    await expect
      .poll(() => stored(server.current()))
      .toEqual(['seeAlso:PW_Rel_B']);
  });

  test('one relation type’s row is removed and the others stay', async () => {
    const { server } = await openTerm(
      termA([related('PW_Rel_B'), related('PW_Rel_C', 'seeAlso')])
    );
    await editRelations();
    // Rows are one per relation type; pick the Related To row by its trigger.
    await userEvent.click(
      rows()
        .filter({
          has: page.getByCSS('button[aria-haspopup="listbox"]').filter({
            hasText: 'Related To',
          }),
        })
        .getByCSS('[data-testid^="remove-row-"]')
    );
    await save();

    await expect.element(shown('PW_Rel_B')).not.toBeInTheDocument();
    await expect.element(shown('PW_Rel_C')).toBeVisible();
    await expect
      .poll(() => stored(server.current()))
      .toEqual(['seeAlso:PW_Rel_C']);
  });

  test('three relations, two of them to the same term, are saved and kept after a reload', async () => {
    const { server, reload } = await openTerm(termA());
    await userEvent.click(page.getByTestId('related-term-add-button'));
    await pickTerm(rows().first(), 'PW_Rel_B');
    const second = await addRow();
    await pickType(second, 'Narrower');
    await pickTerm(second, 'PW_Rel_B');
    const third = await addRow();
    await pickType(third, 'Has Part');
    await pickTerm(third, 'PW_Rel_D');
    await save();

    await expect
      .poll(() => stored(server.current()))
      .toEqual(['hasPart:PW_Rel_D', 'narrower:PW_Rel_B', 'relatedTo:PW_Rel_B']);

    await reload();

    for (const label of ['Related To', 'Narrower', 'Has Part']) {
      await expect.element(typeShown(label)).toBeVisible();
    }

    await expect.element(shown('PW_Rel_D')).toBeVisible();
  });

  test.each([
    ['broader', 'Broader'],
    ['narrower', 'Narrower'],
    ['partOf', 'Part Of'],
    ['hasPart', 'Has Part'],
  ])('a relation stored as %s is labelled %s', async (relationType, label) => {
    await openTerm(termA([related('PW_Rel_B', relationType)]));

    await expect.element(shown('PW_Rel_B')).toBeVisible();
    await expect.element(typeShown(label)).toBeVisible();
  });

  test('related terms past five hide behind a toggle that shows and hides them', async () => {
    const more = NAMES.filter((name) => name.startsWith('PW_Rel_More_'));
    await openTerm(termA(more.map((name) => related(name))));
    const visible = () => more.filter((name) => shown(name).query()).length;
    const toggle = page.getByTestId('related-terms-toggle-relatedTo');

    await expect.poll(visible).toBe(5);

    await userEvent.click(toggle);

    await expect.poll(visible).toBe(7);

    await userEvent.click(toggle);

    await expect.poll(visible).toBe(5);
  });

  test('a related term opens its own page', async () => {
    await openTerm(termA([related('PW_Rel_B')]));
    await userEvent.click(shown('PW_Rel_B'));

    await expect.poll(currentUrl).toBe(`/glossary/${fqn('PW_Rel_B')}`);
  });
});

describe('A term’s synonyms and references', suiteTimeout(200_000), () => {
  test('synonyms and references are each added, then removed', async () => {
    const { server } = await openTerm(termA());
    await userEvent.click(page.getByTestId('synonym-add-button'));
    const synonyms = page.getByTestId('synonyms-select').getByRole('combobox');
    await userEvent.fill(synonyms, 'PW_Syn');
    await userEvent.keyboard('{Enter}');
    await userEvent.click(page.getByTestId('save-synonym-btn'));

    await expect.element(page.getByTestId('PW_Syn')).toBeVisible();

    await userEvent.click(
      page.getByTestId('synonyms-container').getByTestId('edit-button')
    );
    await userEvent.click(page.getByTestId('remove-synonym-PW_Syn'));
    await userEvent.click(page.getByTestId('save-synonym-btn'));

    await expect.element(page.getByTestId('PW_Syn')).not.toBeInTheDocument();

    await userEvent.click(page.getByTestId('term-references-add-button'));
    const modal = page.getByTestId('glossary-term-references-modal');
    await userEvent.fill(modal.getByCSS('#references_0_name'), 'PW_Ref');
    await userEvent.fill(
      modal.getByCSS('#references_0_endpoint'),
      'https://example.com'
    );
    await userEvent.click(modal.getByTestId('save-btn'));

    await expect
      .element(page.getByTestId('reference-link-PW_Ref'))
      .toBeVisible();

    await userEvent.click(
      page.getByTestId('references-container').getByTestId('edit-button')
    );
    await userEvent.click(modal.getByTestId('delete-ref-btn'));
    await userEvent.click(modal.getByTestId('save-btn'));

    await expect
      .element(page.getByTestId('reference-link-PW_Ref'))
      .not.toBeInTheDocument();
    await expect.poll(() => server.current().synonyms ?? []).toEqual([]);
    await expect.poll(() => server.current().references ?? []).toEqual([]);
  });
});
