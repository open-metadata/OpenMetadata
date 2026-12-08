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
 * The entity loops of playwright/e2e/Features/DataAssetRules{Enabled,Disabled}.spec.ts:
 * with every Data Asset Rule on, an asset's pickers take one team owner, one
 * domain, one data product and (on a Table) one glossary term, each new pick
 * replacing the last. With every rule off they take users and a team
 * together, two domains, two data products and two glossary terms. Real page,
 * real pickers; only the network is mocked, with the rules served the way
 * SystemResource serves them. Each step asserts what the page sent and what it
 * shows after the round trip.
 *
 * That the server enforces the rules, and accepts these writes once they are
 * off, is DataAssetRulesIT.
 */
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  entityConfig,
  EntityLabel,
  EntityLike,
  ENTITY_LABELS,
  expectOwners,
  header,
  mountEntityPage,
  openOwnerPicker,
  PageConfig,
  pickGlossaryTerm,
  searchLanded,
  sentSearches,
  setUserOwners,
  tagFqns,
  TEAMS,
  toggleDataProducts,
  toggleDomain,
  USERS,
} from '../entity-matrix/entityMatrix';
import {
  serviceConfigOf,
  ServiceLabel,
  SERVICE_LABELS,
} from '../entity-matrix/serviceEntity.contract';
import { DATA_PRODUCTS, DOMAINS } from '../fixtures/domains';
import {
  EntityServer,
  SEEDED_ENTITY_RULES,
  ServedEntityRule,
} from '../fixtures/entityPage';
import { GLOSSARY_TERMS } from '../fixtures/glossary';
import { serveEmptyLists } from '../fixtures/hierarchy';
import { ADMIN } from '../fixtures/personas';
import { networkIdle } from '../network';
import { scaled, suiteTimeout } from '../timeouts';

/** Every seeded rule, switched on (the specs' `DATA_ASSET_RULES`). */
export const ALL_RULES_ON: ServedEntityRule[] = SEEDED_ENTITY_RULES.map(
  (rule) => ({ ...rule, enabled: true })
);

/** Every seeded rule, switched off: the server then serves none. */
export const ALL_RULES_OFF: ServedEntityRule[] = SEEDED_ENTITY_RULES.map(
  (rule) => ({ ...rule, enabled: false })
);

/** An API collection's page; the matrix has no other use for it. */
const API_COLLECTION: PageConfig = {
  url: '/apiCollection/pw_api_service.pw_api_collection',
  endpoint: 'apiCollections',
  make: (): EntityLike => ({
    id: '00000000-0000-4000-8000-0000000a9c02',
    name: 'pw_api_collection',
    displayName: 'PW API Collection',
    description: '',
  }),
  serveExtras: () => serveEmptyLists(['/api/v1/apiEndpoints']),
};

export type RuledLabel = EntityLabel | ServiceLabel | 'ApiCollection';

/** The specs' 28 types: the matrix's data assets, its services, and API collections. */
export const DATA_ASSET_LABELS: RuledLabel[] = [...ENTITY_LABELS];
export const SERVICE_LEVEL_LABELS: RuledLabel[] = [
  ...SERVICE_LABELS,
  'ApiCollection',
];

const configOf = (label: RuledLabel): PageConfig => {
  if (label === 'ApiCollection') {
    return API_COLLECTION;
  }

  return (ENTITY_LABELS as string[]).includes(label)
    ? entityConfig(label as EntityLabel)
    : serviceConfigOf(label as ServiceLabel);
};

const fqns = (refs: { fullyQualifiedName?: string }[] = []) =>
  refs.map((ref) => ref.fullyQualifiedName);

const ownerIds = (server: EntityServer<EntityLike>) =>
  (server.current().owners ?? []).map((owner) => owner.id).sort();

const teamsPanel = () => page.getByTestId('owner-select-teams-panel');

/** Finds `team` on the owner picker's Teams tab and clicks it. */
const clickTeam = async (team: (typeof TEAMS)[number]) => {
  await openOwnerPicker('Teams');
  const from = sentSearches().length;
  await userEvent.fill(
    page.getByTestId('owner-select-teams-search-bar'),
    team.displayName
  );
  // The option may already be listed; wait for the debounced search too, so
  // it cannot fire after the test and land unmocked in the next one.
  await searchLanded(from, 'team', team.displayName);
  await userEvent.click(
    teamsPanel()
      .getByTestId('owner-option')
      .filter({ hasText: team.displayName })
  );
};

const domainSearch = () => page.getByTestId('domain-selectable-tree-search');
const domainPopover = () => page.getByTestId('domain-selectable-tree-popover');

/** Ticks `domain` in the multi-select domain picker and applies. */
const addDomain = async (domain: (typeof DOMAINS)[number]) => {
  const node = page.getByTestId(`tree-node-${domain.fullyQualifiedName}`);
  await userEvent.click(page.getByTestId('add-domain'));
  await userEvent.fill(domainSearch(), domain.name);
  // The search runs 300 ms after typing and replaces the tree with its hits;
  // wait for the other domain to leave so the click lands on the final node.
  for (const other of DOMAINS) {
    if (other !== domain) {
      await expect
        .element(page.getByTestId(`tree-node-${other.fullyQualifiedName}`))
        .not.toBeInTheDocument();
    }
  }
  await userEvent.click(node);
  await userEvent.click(domainPopover().getByTestId('update-btn'));

  await expect.element(domainSearch()).not.toBeInTheDocument();
};

const dataProductSearches = () =>
  sentSearches().filter((query) => query.get('index') === 'dataProduct');

const glossaryPanel = () => page.getByTestId('KnowledgePanel.GlossaryTerms');

const pickTerm = (term: (typeof GLOSSARY_TERMS)[number]) => {
  const container = glossaryPanel().getByTestId('glossary-container');

  return pickGlossaryTerm(
    container
      .getByTestId('add-tag')
      .or(container.getByTestId('edit-button'))
      .first(),
    term,
    true
  );
};

const termFqns = (server: EntityServer<EntityLike>) =>
  tagFqns(server.current()).filter((fqn) =>
    GLOSSARY_TERMS.some((term) => term.fullyQualifiedName === fqn)
  );

const domainChip = (domain: (typeof DOMAINS)[number]) =>
  header().getByTestId(`domain-tag-${domain.fullyQualifiedName}`);
const productChip = (product: (typeof DATA_PRODUCTS)[number]) =>
  page
    .getByTestId('KnowledgePanel.DataProducts')
    .getByTestId(`data-product-${product.fullyQualifiedName}`);
const termChip = (term: (typeof GLOSSARY_TERMS)[number]) =>
  glossaryPanel().getByTestId(`tag-${term.fullyQualifiedName}`);

/**
 * Waits until the server holds `want` and the page shows exactly `shown` of
 * `all`. The mock records a write before the page reads its answer, so the
 * next pick waits for the page too; it would otherwise open a picker that the
 * answer's re-render then closes.
 */
const expectHeld = async <T,>(
  held: () => (string | undefined)[],
  want: T[],
  fqn: (item: T) => string | undefined,
  all: T[],
  chip: (item: T) => ReturnType<typeof page.getByTestId>
) => {
  await expect.poll(() => [...held()].sort()).toEqual(want.map(fqn).sort());

  for (const item of all) {
    await (want.includes(item)
      ? expect.element(chip(item)).toBeVisible()
      : expect.element(chip(item)).not.toBeInTheDocument());
  }
};

const byFqn = (item: { fullyQualifiedName?: string }) =>
  item.fullyQualifiedName;

/** With every rule on: one team, one domain, one data product, one Table term. */
const singleValuedPicks = async (
  server: EntityServer<EntityLike>,
  label: RuledLabel
) => {
  // A team owner is applied on click and closes the picker.
  await clickTeam(TEAMS[0]);
  await expectOwners(server, [TEAMS[0]]);

  await expect
    .element(page.getByTestId('select-owner-tabs'))
    .not.toBeInTheDocument();

  // A domain is applied on click; the next one replaces it.
  for (const domain of [DOMAINS[1], DOMAINS[0]]) {
    await toggleDomain(domain);
    await expectHeld(
      () => fqns(server.current().domains),
      [domain],
      byFqn,
      DOMAINS,
      domainChip
    );
  }

  if (!label.endsWith('Service')) {
    // Both products are in DOMAINS[0]; picking the second replaces the first,
    // and the search stays in the asset's domain.
    const from = dataProductSearches().length;
    for (const product of [DATA_PRODUCTS[0], DATA_PRODUCTS[1]]) {
      await toggleDataProducts(server, [product]);
      await expectHeld(
        () => fqns(server.current().dataProducts),
        [product],
        byFqn,
        DATA_PRODUCTS,
        productChip
      );
    }

    for (const query of dataProductSearches().slice(from)) {
      expect(query.get('query_filter')).toContain(
        DOMAINS[0].fullyQualifiedName
      );
    }
  }

  if (label === 'Table') {
    for (const term of GLOSSARY_TERMS) {
      await pickTerm(term);
      await expectHeld(
        () => termFqns(server),
        [term],
        byFqn,
        GLOSSARY_TERMS,
        termChip
      );
    }
  }
};

/** With every rule off: users and a team, two domains, two products, two terms. */
const multiValuedPicks = async (
  server: EntityServer<EntityLike>,
  label: RuledLabel
) => {
  await setUserOwners([USERS[0], USERS[1]]);
  await expectOwners(server, [USERS[0], USERS[1]]);

  // Several teams may be picked now, so the Teams tab has its own Update.
  await clickTeam(TEAMS[0]);
  await userEvent.click(teamsPanel().getByTestId('selectable-list-update-btn'));
  await expect
    .poll(() => ownerIds(server))
    .toEqual([USERS[0].id, USERS[1].id, TEAMS[0].id].sort());

  for (const owner of [USERS[0], USERS[1], TEAMS[0]]) {
    await expect.element(header().getByTestId(owner.displayName)).toBeVisible();
  }

  await addDomain(DOMAINS[0]);
  await expectHeld(
    () => fqns(server.current().domains),
    [DOMAINS[0]],
    byFqn,
    [DOMAINS[0]],
    domainChip
  );
  // Two domains fold into one chip and a "+1" toggle.
  await addDomain(DOMAINS[1]);
  await expect
    .poll(() => fqns(server.current().domains))
    .toEqual(fqns(DOMAINS));
  await expect.element(page.getByTestId('show-all-domains')).toBeVisible();

  if (!label.endsWith('Service')) {
    const from = dataProductSearches().length;
    const products = [DATA_PRODUCTS[0], DATA_PRODUCTS[1]];
    for (const [i, product] of products.entries()) {
      await toggleDataProducts(server, [product]);
      await expectHeld(
        () => fqns(server.current().dataProducts),
        products.slice(0, i + 1),
        byFqn,
        products,
        productChip
      );
    }

    // Domain validation is off, so the search is not scoped to a domain.
    for (const query of dataProductSearches().slice(from)) {
      for (const domain of DOMAINS) {
        expect(query.get('query_filter') ?? '').not.toContain(
          domain.fullyQualifiedName
        );
      }
    }
  }

  for (const [i, term] of GLOSSARY_TERMS.entries()) {
    await pickTerm(term);
    await expectHeld(
      () => termFqns(server),
      GLOSSARY_TERMS.slice(0, i + 1),
      byFqn,
      GLOSSARY_TERMS,
      termChip
    );
  }
};

export const describeDataAssetRules = (
  rulesOn: boolean,
  labels: RuledLabel[]
) => {
  const rules = rulesOn ? ALL_RULES_ON : ALL_RULES_OFF;

  describe.each(labels)(
    `Data asset rules ${rulesOn ? 'on' : 'off'}: %s`,
    suiteTimeout(90_000),
    (label) => {
      let server: EntityServer<EntityLike>;

      beforeEach(async () => {
        ({ server } = await mountEntityPage(
          configOf(label),
          ADMIN,
          undefined,
          rules
        ));
        // The pickers hold their strict defaults until the rules have loaded.
        await networkIdle();
      }, scaled(90_000));

      test(
        rulesOn
          ? 'each picker takes one value, a new pick replacing the last'
          : 'the pickers take several owners, domains, products and terms',
        () =>
          rulesOn
            ? singleValuedPicks(server, label)
            : multiValuedPicks(server, label)
      );
    }
  );
};
