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
 * The rule-building half of playwright/e2e/Pages/DataContractsSemanticRules.spec.ts
 * (and the Contains / Not Contains tests of DataContracts.spec.ts): a semantic
 * built in the contract editor's query builder from one field, an operator
 * and a value, saved with the contract. Each case asserts the JSON Logic rule
 * the page sends; for the cases the spec edits, also the rule the edit sends.
 * Whether a rule passes or fails an asset is the server's concern:
 * DataContractSemanticsRuleIT evaluates these exact rules.
 *
 * One `DataContractSemantics.<Field>.browser.test.tsx` per field calls
 * `describeSemanticRules`, so Vitest runs the fields in parallel.
 */
import { beforeEach, describe, expect, test } from 'vitest';
import { userEvent } from 'vitest/browser';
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
import { DATA_PRODUCTS, DOMAINS } from '../fixtures/domains';
import { GLOSSARY_TERMS } from '../fixtures/glossary';
import { ADMIN } from '../fixtures/personas';
import { serveSearch } from '../fixtures/search';
import { makeTable, TABLE_FQN } from '../fixtures/table';
import { CLASSIFICATION_TAGS } from '../fixtures/tags';
import { scaled, suiteTimeout } from '../timeouts';
import {
  editorTab,
  fillContractName,
  fillSemanticRule,
  nameSemantic,
  openContractTab,
  pickAction,
  RuleValue,
  saveButton,
  saveSemantic,
  setRuleValue,
  startNewContract,
} from './dataContract';

/** The table the rules are written for, as the search index holds it. */
export const TABLE_DOC = {
  ...makeTable(),
  displayName: 'Orders Daily',
};

export interface RuleCase extends RuleValue {
  /** The Playwright test whose rule this is. */
  spec: string;
  operator: string;
  /** The JSON Logic the page sends for it. */
  rule: unknown;
  /** The spec edits the value and saves again: the new value and rule. */
  edit?: RuleValue & { rule: unknown };
}

const ruleOf = (semantics?: { rule?: string }[]) =>
  JSON.parse(semantics?.[0]?.rule ?? 'null');

export const describeSemanticRules = (field: string, cases: RuleCase[]) => {
  describe(`Contract semantics on ${field}`, suiteTimeout(120_000), () => {
    let server: ContractServer;

    // A worker's first mount loads the entity page's lazy chunks.
    beforeEach(async () => {
      server = serveDataContracts({
        id: TABLE_DOC.id,
        type: 'table',
        fullyQualifiedName: TABLE_FQN,
      });
      serveSuggestions({ user: USERS, team: TEAMS, dataAsset: [TABLE_DOC] });
      await mountEntityPage(entityConfig('Table'), ADMIN);
      // After the page's own search handler, so these answer first.
      serveSearch({
        user: USERS,
        team: TEAMS,
        tag: CLASSIFICATION_TAGS,
        domain: DOMAINS,
        dataProduct: DATA_PRODUCTS,
        glossaryTerm: GLOSSARY_TERMS,
      });
      await openContractTab();
      await startNewContract();
      await fillContractName('semantics_contract');
      await userEvent.click(editorTab('Semantics'));
    }, scaled(90_000));

    test.each(cases)('$spec', async ({ operator, rule, edit, ...value }) => {
      await nameSemantic(0, 'Rule', 'What the asset must hold');
      await fillSemanticRule(0, { field, operator, ...value });
      await saveSemantic(0, 'Rule');
      await userEvent.click(saveButton());

      await expect.poll(() => server.creates.length).toBe(1);
      expect(ruleOf(server.creates[0].semantics)).toEqual(rule);

      if (edit) {
        await pickAction('contract-edit-button');
        await userEvent.click(editorTab('Semantics'));
        await setRuleValue(0, edit);
        await userEvent.click(saveButton());

        await expect.poll(() => server.patches.length).toBe(1);
        // The rule the contract holds once the PATCH is applied.
        expect(ruleOf(server.current()?.semantics)).toEqual(edit.rule);
      }
    });
  });
};
