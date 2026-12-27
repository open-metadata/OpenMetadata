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
 * Setting the properties of an article where they are shown. The whole signed-in app is real; only
 * the network is mocked.
 */
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { Operation } from '../../../../generated/entity/policies/policy';
import {
  openArticle,
  pickMode,
} from '../../../../test/browser/app-mode/articlePage';
import {
  pickGlossaryTerm,
  pickTag,
  servePickers,
  USERS,
} from '../../../../test/browser/entity-matrix/entityMatrix';
import {
  DATA_PRODUCTS,
  DOMAINS,
} from '../../../../test/browser/fixtures/domains';
import { GLOSSARY_TERMS } from '../../../../test/browser/fixtures/glossary';
import { makeArticle } from '../../../../test/browser/fixtures/knowledgePages';
import {
  ADMIN,
  DATA_CONSUMER,
  DENIED_EVERY_OPERATION,
  Persona,
} from '../../../../test/browser/fixtures/personas';
import { suiteTimeout } from '../../../../test/browser/timeouts';

const ARTICLE = makeArticle(1, {
  displayName: 'Credit Risk Reporting Rules',
  description: '<p>Report open tradelines.</p>',
});
const [DOMAIN] = DOMAINS;
const [PRODUCT] = DATA_PRODUCTS;
const [TERM] = GLOSSARY_TERMS;
const [OWNER, REVIEWER] = USERS;
const TAG = 'PII.None';
const ORDERS = {
  id: '0a8f0c1e-0000-4000-8000-000000000901',
  name: 'orders',
  displayName: 'orders',
  fullyQualifiedName: 'shop.sales.orders',
  entityType: 'table',
};
const CERTIFICATE = 'Certification.Gold';
/** May set the tags of an article, and not its text. */
const TAGGER: Persona = {
  user: DATA_CONSUMER.user,
  allowed: [Operation.ViewAll, Operation.EditTags],
};

const card = () => page.getByTestId('article-properties');
const property = (label: string) =>
  card()
    .getByTestId('article-property')
    .filter({ has: page.getByText(label, { exact: true }) });
/** The button that opens a property's picker: a pencil, or "Add" while it is empty. */
const setter = (label: string) =>
  property(label).getByRole('button', {
    name: new RegExp(`^(Add|Edit) ${label}`),
  });

const openProperties = async (persona: Persona) => {
  const { pages } = await openArticle(persona, ARTICLE, [], () => {
    servePickers({ dataAsset: [ORDERS] });
  });
  await userEvent.click(page.getByRole('button', { name: 'Show properties' }));

  await expect.element(card()).toBeVisible();

  return { read: () => pages.current(ARTICLE.id), pages };
};

const showMore = () =>
  userEvent.click(card().getByRole('button', { name: 'Show 5 more' }));

const pickPerson = async (label: string, name: string) => {
  await userEvent.click(setter(label));
  await userEvent.click(
    page.getByTestId('select-owner-tabs').getByRole('tab', { name: 'Users' })
  );
  await userEvent.click(
    page.getByTestId('owner-option').filter({ hasText: name })
  );
  await userEvent.click(
    page
      .getByTestId('owner-select-users-panel')
      .getByTestId('selectable-list-update-btn')
  );

  await expect.element(property(label)).toHaveTextContent(name);
};

describe('The properties of an article', suiteTimeout(180_000), () => {
  beforeEach(() => localStorage.clear());

  test('the card opens with four properties and shows the other five on request', async () => {
    await openProperties(ADMIN);

    await expect
      .poll(() =>
        card()
          .getByRole('term')
          .all()
          .map((term) => term.element().textContent)
      )
      .toEqual(['Domains', 'Owners', 'Tier', 'Certification']);

    await showMore();

    await expect
      .poll(() =>
        card()
          .getByRole('term')
          .all()
          .map((term) => term.element().textContent)
      )
      .toEqual([
        'Domains',
        'Owners',
        'Tier',
        'Certification',
        'Tags',
        'Glossary Terms',
        'Data Products',
        'Reviewers',
        'Data Assets',
      ]);

    await userEvent.click(card().getByRole('button', { name: 'Show less' }));

    await expect.element(property('Tags')).not.toBeInTheDocument();
  });

  test('the owner and the reviewers are set', async () => {
    const { read } = await openProperties(ADMIN);
    await showMore();

    await expect.element(property('Owners')).toHaveTextContent(/^OwnersAdd$/);

    await pickPerson('Owners', OWNER.displayName);
    await pickPerson('Reviewers', REVIEWER.displayName);

    expect(read()?.owners?.map(({ id }) => id)).toEqual([OWNER.id]);
    expect(read()?.reviewers?.map(({ id }) => id)).toEqual([REVIEWER.id]);
  });

  test('a tag, a term and the tier are set without losing one another', async () => {
    const { read } = await openProperties(ADMIN);
    await showMore();

    await pickTag(setter('Tags'), TAG, true);

    await expect.element(setter('Tags')).toHaveAccessibleName('Edit Tags');

    await pickGlossaryTerm(setter('Glossary Terms'), TERM, true);

    await expect
      .element(property('Glossary Terms'))
      .toHaveTextContent(TERM.displayName ?? '');

    await userEvent.click(setter('Tier'));
    await userEvent.click(
      page.getByTestId('drop-down-menu').getByTestId('Tier.Tier1')
    );

    await expect.element(property('Tier')).toHaveTextContent('Tier1');
    expect(
      read()
        ?.tags?.map(({ tagFQN }) => tagFQN)
        .sort()
    ).toEqual([TAG, TERM.fullyQualifiedName, 'Tier.Tier1'].sort());
  });

  test('an article is certified', async () => {
    const { read } = await openProperties(ADMIN);

    await userEvent.click(setter('Certification'));
    await userEvent.click(page.getByRole('menuitemradio', { name: 'Gold' }));

    await expect.element(property('Certification')).toHaveTextContent('Gold');
    expect(read()?.certification?.tagLabel.tagFQN).toBe(CERTIFICATE);
  });

  test('the domain changes who can see the article and opens its data products', async () => {
    const { read } = await openProperties(ADMIN);
    await showMore();

    await expect
      .element(property('Data Products'))
      .toHaveTextContent('Select a domain to add data product.');
    await expect.element(setter('Data Products')).not.toBeInTheDocument();

    await userEvent.hover(setter('Domains'));

    await expect
      .element(page.getByRole('tooltip'))
      .toHaveTextContent('who can see the article');

    await userEvent.click(setter('Domains'));
    await userEvent.click(
      page.getByTestId(`tree-node-${DOMAIN.fullyQualifiedName}`)
    );

    await expect
      .element(property('Domains'))
      .toHaveTextContent(DOMAIN.displayName ?? '');
    await expect
      .element(page.getByTestId('article-status'))
      .toHaveTextContent(DOMAIN.displayName ?? '');

    await userEvent.click(setter('Data Products'));
    const menu = page.getByTestId('drop-down-menu');
    await userEvent.click(menu.getByTestId(PRODUCT.fullyQualifiedName ?? ''));
    await userEvent.click(menu.getByTestId('update-btn'));

    await expect
      .element(property('Data Products'))
      .toHaveTextContent(PRODUCT.displayName ?? '');
    expect(read()?.dataProducts?.map(({ id }) => id)).toEqual([PRODUCT.id]);
  });

  test('data assets are saved once, when the picker closes', async () => {
    const { pages, read } = await openProperties(ADMIN);
    await showMore();
    await userEvent.click(setter('Data Assets'));
    await userEvent.click(page.getByRole('option', { name: /orders/ }));

    expect(pages.patches).toEqual([]);

    await userEvent.keyboard('{Escape}');

    await expect
      .element(property('Data Assets'))
      .toHaveTextContent(ORDERS.fullyQualifiedName);
    await expect
      .element(page.getByTestId('article-status'))
      .toHaveTextContent('1 data asset');
    expect(read()?.relatedEntities?.map(({ id }) => id)).toEqual([ORDERS.id]);
  });

  test('nothing is set while the article is only viewed', async () => {
    await openProperties(ADMIN);

    await expect.element(setter('Owners')).toBeVisible();

    await pickMode('Viewing');

    await expect.element(property('Owners')).toHaveTextContent('OwnersNone');
    await expect.element(setter('Owners')).not.toBeInTheDocument();
  });

  test('someone sets only what their permissions allow', async () => {
    await openProperties(TAGGER);
    await showMore();

    await expect.element(setter('Tags')).toBeVisible();
    await expect.element(setter('Owners')).not.toBeInTheDocument();
    await expect.element(setter('Domains')).not.toBeInTheDocument();
  });

  test('someone who may only read sees the properties as text', async () => {
    await openProperties(DENIED_EVERY_OPERATION);
    await showMore();

    await expect.element(property('Owners')).toHaveTextContent('OwnersNone');
    await expect
      .element(card().getByRole('button', { name: /^(Add|Edit)/ }))
      .not.toBeInTheDocument();
  });
});
