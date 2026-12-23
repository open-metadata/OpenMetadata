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
 * The Semantics tab of the contract editor, from
 * playwright/e2e/Pages/DataContracts.spec.ts and the field validation test of
 * DataContractsSemanticRules.spec.ts: semantics with several rules, adding,
 * editing and deleting semantics, the tier, tag and glossary term rules, and
 * the form's required-field errors. Real page, real query builder; only the
 * network is mocked. Whether a rule passes an asset is the server's concern:
 * DataContractSemanticsRuleIT.
 */
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  entityConfig,
  mountEntityPage,
  TEAMS,
  USERS,
} from '../entity-matrix/entityMatrix';
import {
  ContractServer,
  serveDataContracts,
  serveSuggestions,
} from '../fixtures/dataContracts';
import { GLOSSARY_TERMS } from '../fixtures/glossary';
import { ADMIN } from '../fixtures/personas';
import { serveSearch } from '../fixtures/search';
import { makeTable, TABLE_FQN } from '../fixtures/table';
import { CLASSIFICATION_TAGS, PERSONAL_DATA_PERSONAL } from '../fixtures/tags';
import { scaled, suiteTimeout } from '../timeouts';
import {
  editorTab,
  fillContractName,
  fillSemanticRule,
  nameSemantic,
  openContractTab,
  rule,
  saveButton,
  saveSemantic,
  semanticCard,
  startNewContract,
} from './dataContract';

const addRule = () => userEvent.click(page.getByTestId('add-new-rule-btn'));

/** The spec's first semantic: owned by a user, and described. */
const addOwnedAndDescribed = async () => {
  await nameSemantic(0, 'Owned and described', 'Owner and description');
  await fillSemanticRule(0, {
    field: 'Owners',
    operator: 'Is',
    pick: USERS[0].displayName,
  });
  await addRule();
  await fillSemanticRule(1, { field: 'Description', operator: 'Is Set' });
  await saveSemantic(0, 'Owned and described');
};

/** The spec's second semantic: a display name is set. */
const addHasDisplayName = async () => {
  await userEvent.click(page.getByTestId('add-semantic-button'));
  await nameSemantic(1, 'Has a display name', 'Display name is set');
  await fillSemanticRule(0, { field: 'Display Name', operator: 'Is Set' });
  await saveSemantic(1, 'Has a display name');
};

describe('Contract semantics editor', suiteTimeout(120_000), () => {
  let server: ContractServer;

  beforeEach(async () => {
    server = serveDataContracts({
      id: makeTable().id,
      type: 'table',
      fullyQualifiedName: TABLE_FQN,
    });
    serveSuggestions({ user: USERS, team: TEAMS });
    await mountEntityPage(entityConfig('Table'), ADMIN);
    // After the page's own search handler, so this one answers first.
    serveSearch({
      user: USERS,
      team: TEAMS,
      tag: CLASSIFICATION_TAGS,
      glossaryTerm: GLOSSARY_TERMS,
    });
    await openContractTab();
    await startNewContract();
    await fillContractName('semantics_contract');
    await userEvent.click(editorTab('Semantics'));

    await expect
      .element(page.getByTestId('add-semantic-button'))
      .toBeDisabled();
  }, scaled(90_000));

  test('should allow adding a semantic with multiple rules', async () => {
    await addOwnedAndDescribed();

    await expect
      .element(semanticCard(0).getByText('Owner and description'))
      .toBeVisible();

    await userEvent.click(semanticCard(0).getByCSS('.expand-collapse-icon'));

    await expect
      .element(page.getByCSS('.semantic-rule-editor-view-only'))
      .toBeVisible();
  });

  test('should allow adding a second semantic and verify its rule', async () => {
    await addOwnedAndDescribed();
    await addHasDisplayName();

    await expect
      .element(semanticCard(1).getByText('Display name is set'))
      .toBeVisible();
  });

  test('should allow editing a semantic and reflect changes', async () => {
    await nameSemantic(0, 'Owned', 'Owned by a user');
    await fillSemanticRule(0, {
      field: 'Owners',
      operator: 'Is',
      pick: USERS[0].displayName,
    });
    await saveSemantic(0, 'Owned');
    await userEvent.click(semanticCard(0).getByTestId('edit-semantic-0'));
    await userEvent.fill(
      page.getByCSS('#semantics_0_name'),
      'Edited Semantic Name'
    );
    await saveSemantic(0, 'Edited Semantic Name');

    await userEvent.click(saveButton());

    await expect.poll(() => server.creates.length).toBe(1);
    expect(server.creates[0].semantics?.[0].name).toBe('Edited Semantic Name');
  });

  test('should allow deleting a semantic and remove it from the list', async () => {
    await addOwnedAndDescribed();
    await addHasDisplayName();
    await userEvent.click(page.getByTestId('delete-semantic-1'));

    await expect.element(semanticCard(1)).not.toBeInTheDocument();
    await expect.element(semanticCard(0)).toBeVisible();
  });

  test.each([
    {
      spec: 'Semantic with Contains Operator should work for Tier, Tag and Glossary',
      operator: 'Contains',
      negated: false,
    },
    {
      spec: 'Semantic with Not_Contains Operator should work for Tier, Tag and Glossary',
      operator: 'Not Contains',
      negated: true,
    },
  ])('$spec', async ({ operator, negated }) => {
    await nameSemantic(0, 'Classified', 'Tier, tag and term');
    await fillSemanticRule(0, { field: 'Tier', operator, pick: 'Tier1' });
    await addRule();
    await fillSemanticRule(1, {
      field: 'Tags',
      operator,
      // Tag options are labelled by FQN, so same-named tags in two classifications can be told apart.
      pick: PERSONAL_DATA_PERSONAL.fullyQualifiedName ?? '',
    });
    await addRule();
    await fillSemanticRule(2, {
      field: 'Glossary Term',
      operator,
      pick: GLOSSARY_TERMS[0].name,
    });
    await saveSemantic(0, 'Classified');
    await userEvent.click(saveButton());

    await expect.poll(() => server.creates.length).toBe(1);

    const clauses = [
      'Tier.Tier1',
      PERSONAL_DATA_PERSONAL.fullyQualifiedName,
      GLOSSARY_TERMS[0].fullyQualifiedName,
    ].map((fqn) => {
      const has = {
        some: [{ var: 'tags' }, { contains: [{ var: 'tagFQN' }, [fqn]] }],
      };

      return negated ? { '!': has } : has;
    });

    expect(JSON.parse(server.creates[0].semantics?.[0].rule ?? '')).toEqual({
      and: clauses,
    });
  });

  test('Validate semantics fields', async () => {
    await userEvent.click(page.getByTestId('save-semantic-button'));

    for (const error of [
      'Rule is required.',
      'Name is required.',
      'Description is required.',
    ]) {
      await expect.element(page.getByText(error)).toBeVisible();
    }

    await expect
      .element(page.getByTestId('delete-condition-button'))
      .not.toBeInTheDocument();

    await nameSemantic(0, 'Owned', 'Has an owner');
    await fillSemanticRule(0, { field: 'Owners', operator: 'Is Set' });
    await addRule();

    await expect
      .poll(() => page.getByTestId('delete-condition-button').elements())
      .toHaveLength(2);

    await userEvent.click(page.getByTestId('delete-condition-button').first());

    await expect
      .element(page.getByTestId('delete-condition-button'))
      .not.toBeInTheDocument();
    await expect.element(page.getByText('Rule is required.')).toBeVisible();

    await fillSemanticRule(0, { field: 'Owners', operator: 'Is Set' });

    await expect
      .element(page.getByText('Rule is required.'))
      .not.toBeInTheDocument();
    expect(rule(0).query()).not.toBeNull();
  });
});
