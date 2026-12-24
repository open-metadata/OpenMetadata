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
 * A persona's AI context rules: adding, editing and deleting a rule, what the
 * rule editor offers per entity type, the filter it builds and refuses, and
 * the sections and description it sends. What the server does with a rule is
 * PersonaAIContextIT's job.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { Locator, page, userEvent } from 'vitest/browser';
import { EntityType } from '../../../enums/entity.enum';
import {
  ContextRule,
  ContextSection,
} from '../../../generated/type/personaContextDefinition';
import '../entity-matrix/entityMatrix';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { closeToastsAfterEach } from '../session';
import { suiteTimeout } from '../timeouts';
import {
  openPersonaContext,
  PROBE_RULE,
  RULE_ID,
  servePersonaContext,
  writesTo,
} from './personaAIContext';

closeToastsAfterEach();

const SEMANTIC_RULE: ContextRule = {
  alwaysInContext: false,
  entityType: EntityType.TABLE,
  fullyRendered: false,
  id: RULE_ID,
  matchedCount: 142,
  maxAssets: 50,
  name: 'Semantic layer tables',
  sections: [ContextSection.Description, ContextSection.Schema],
};

const heading = () => page.getByTestId('form-heading');
const drawer = () => page.getByRole('dialog');
const ruleCard = (name: string) =>
  page.getByTestId('context-rule-card').filter({ hasText: name });

/** Opens the Add Rule drawer once it has finished sliding in. */
const openAddRule = async (from = 'empty-add-context-rule') => {
  await userEvent.click(page.getByTestId(from));

  await expect.element(heading()).toHaveTextContent('Add Rule');
  await expect
    .element(page.getByRole('dialog', { name: 'Add Rule' }))
    .toBeVisible();
  // A press while the drawer slides in lands on a moving control.
  await expect
    .poll(() => document.querySelectorAll('[data-entering]').length)
    .toBe(0);
};

const fillName = (name: string) =>
  userEvent.fill(page.getByTestId('context-rule-name'), name);

const saveRule = () =>
  userEvent.click(page.getByRole('button', { name: 'Save Rule' }));

/** The rule the editor created, once its POST has landed. */
const createdRule = async (server: ReturnType<typeof servePersonaContext>) => {
  await expect.poll(() => writesTo(server, 'POST', '/rules').length).toBe(1);

  return writesTo(server, 'POST', '/rules')[0].body as ContextRule;
};

/**
 * Presses the arrow keys until `target` is its list's focused option. Picks go
 * by keyboard here: the drawer's popups open near the bottom of the viewport,
 * a pointer click scrolls the page to reach the option, and react-aria closes
 * a popup when the page under its trigger scrolls.
 */
const focusOption = async (target: Locator) => {
  await expect.element(target).toBeInTheDocument();

  const list = target.element().closest('[role=listbox]') as Element;
  const options = () => [...list.querySelectorAll('[role=option]')];
  const focused = () =>
    options().findIndex((o) => o.hasAttribute('data-focused'));
  // A late re-render can refilter the list, so the target's index is re-read every step.
  const goal = () => options().indexOf(target.element());
  for (let step = 0; step <= options().length && focused() !== goal(); step++) {
    const from = focused();
    await userEvent.keyboard(from < goal() ? '{ArrowDown}' : '{ArrowUp}');

    await expect.poll(focused).not.toBe(from);
  }

  await expect.element(target).toHaveAttribute('data-focused');
};

const optionNamed = (label: string) =>
  page.getByRole('option', { name: label, exact: true });

/** Picks `label` in the entity-type Select. */
const pickEntityType = async (label: string) => {
  const control = page.getByTestId('context-rule-entity-type');

  await expect.element(page.getByRole('listbox')).not.toBeInTheDocument();

  await userEvent.click(control.getByRole('button'));
  await focusOption(optionNamed(label));
  await userEvent.keyboard('{Enter}');

  await expect.element(control).toHaveTextContent(label);
};

/**
 * Picks `label` in a condition's combobox (`filter` types it first), then
 * leaves the box so it commits.
 */
const pickCondition = async (
  control: Locator,
  label: string,
  { filter = false } = {}
) => {
  const input = control.getByRole('combobox');
  if (filter) {
    await userEvent.fill(input, label);
  } else {
    await userEvent.click(input);
  }
  await userEvent.keyboard('{ArrowDown}');
  await focusOption(optionNamed(label));
  await userEvent.keyboard('{Enter}');
  await userEvent.click(heading());

  await expect.element(input).toHaveValue(label);
};

const conditionField = (which: 'first' | 'last' = 'first') =>
  page.getByTestId('advanced-search-field-select')[which]();
const conditionOperator = (which: 'first' | 'last' = 'first') =>
  page.getByTestId('advanced-search-operator-select')[which]();
const deleteConditionButtons = () =>
  page.getByTestId('delete-condition-button');

/** A text value box of a Contains condition, `which` of them. */
const textValue = (which: 'first' | 'last') =>
  drawer()
    .getByCSS(
      '[data-testid=advanced-search-value] input[type="text"]:not([role="combobox"])'
    )
    [which]();

const quickFilterOf = (link: Locator) => {
  const href = link.element().getAttribute('href') ?? '';
  const filter = new URL(href, 'http://localhost').searchParams.get(
    'quickFilter'
  );

  return filter ? JSON.parse(filter) : undefined;
};

const entityTypeQuickFilter = (entityType: EntityType) => ({
  query: { bool: { must: [{ bool: { should: [{ term: { entityType } }] } }] } },
});

/**
 * "Add condition" adds a row that already carries a field and an operator
 * (Owners / Is) with its value empty: the unfinished state under test.
 */
const startConditionWithoutValue = async () => {
  await userEvent.click(page.getByTestId('add-context-condition'));

  await expect
    .poll(() => deleteConditionButtons().elements().length)
    .toBeGreaterThan(0);
};

/** Switches a new rule from search-scoped to preloaded, by keyboard. */
const enablePreloading = async () => {
  const scoped = page
    .getByTestId('context-rule-filtered-in-search')
    .getByRole('switch');

  await expect.element(scoped).toBeChecked();

  // Keyboard, as the sticky footer can cover the switch after scrolling.
  (scoped.element() as HTMLElement).focus();
  await userEvent.keyboard(' ');

  await expect.element(scoped).not.toBeChecked();
};

describe('Persona AI context rules', suiteTimeout(300_000), () => {
  test('configures every entity type, behavior, section, filter, and setting', async () => {
    const server = servePersonaContext([]);
    await openPersonaContext();

    await expect
      .element(page.getByTestId('persona-ai-context-settings-card'))
      .toHaveAttribute('data-disabled', 'true');
    await expect
      .element(page.getByTestId('preview-persona-context'))
      .toBeDisabled();

    await openAddRule();

    await expect.element(page.getByText(/142 entities matched/)).toBeVisible();

    const body = drawer().getByRole('main');

    expect(getComputedStyle(body.element()).overflowY).toBe('auto');

    await fillName('Analytics articles');
    await userEvent.fill(
      page.getByTestId('context-rule-description').getByRole('textbox'),
      'Guidance for dashboard authors'
    );

    await userEvent.click(
      page.getByTestId('context-rule-entity-type').getByRole('button')
    );
    const listbox = page.getByRole('listbox');

    await expect
      .poll(() => listbox.getByRole('option').elements().length)
      .toBe(18);

    for (const option of [
      'Table',
      'Topic',
      'Dashboard',
      'Chart',
      'Data Model',
      'Pipeline',
      'ML Model',
      'Container',
      'Database',
      'Database Schema',
      'Stored Procedure',
      'Search Index',
      'API Collection',
      'API Endpoint',
      'Data Product',
      'Glossary Term',
      'Article',
      'Metric',
    ]) {
      await expect
        .element(listbox.getByRole('option', { name: option, exact: true }))
        .toBeInTheDocument();
    }
    await userEvent.keyboard('{Escape}');
    await pickEntityType('Data Product');

    await expect
      .element(page.getByText(/every asset it contains/))
      .toBeVisible();

    await pickEntityType('Article');

    await expect.element(page.getByText(/Generic content/)).toBeVisible();

    const alwaysIn = page
      .getByTestId('context-rule-always-in-context')
      .getByRole('switch');
    const fullyRendered = page
      .getByTestId('context-rule-fully-rendered')
      .getByRole('switch');

    await expect.element(alwaysIn).toBeChecked();
    await expect.element(fullyRendered).toBeChecked();
    await expect.element(fullyRendered).toBeDisabled();

    for (const section of [
      'Title & summary',
      'Full body',
      'Tags',
      'Related glossary terms',
      'Related assets',
    ]) {
      await expect
        .element(page.getByRole('checkbox', { name: section }))
        .toBeDisabled();
    }

    await expect.element(page.getByText(/18 entities matched/)).toBeVisible();

    await pickEntityType('Metric');
    for (const section of [
      'Definition',
      'Formula / expression',
      'Unit & grain',
      'Owner',
      'Tags',
      'Related assets',
    ]) {
      await expect
        .element(page.getByRole('checkbox', { name: section }))
        .toBeInTheDocument();
    }

    await expect.element(page.getByText(/27 entities matched/)).toBeVisible();

    await pickEntityType('Glossary Term');

    await expect.element(fullyRendered).toBeChecked();
    await expect.element(fullyRendered).toBeDisabled();

    for (const section of [
      'Definition',
      'Synonyms',
      'Related terms',
      'Tags',
      'Related assets',
    ]) {
      await expect
        .element(page.getByRole('checkbox', { name: section }))
        .toBeInTheDocument();
    }

    await expect.element(page.getByText(/143 entities matched/)).toBeVisible();
    // overflowY: auto alone also passes when nothing overflows.
    expect(body.element().scrollHeight).toBeGreaterThan(
      body.element().clientHeight
    );

    await pickEntityType('Table');
    for (const section of [
      'Description',
      'Schema',
      'Keys & Constraints',
      'Tags',
      'Related glossary terms',
      'Join',
      'Related articles',
      'Related metrics',
      'Lineage',
      'Profile',
      'Data Quality',
    ]) {
      await expect
        .element(page.getByRole('checkbox', { name: section }))
        .toBeInTheDocument();
    }

    await userEvent.click(page.getByTestId('add-context-condition'));
    await userEvent.click(
      drawer().getByTestId('advanced-search-conjunction-or')
    );

    await expect.poll(() => deleteConditionButtons().elements().length).toBe(2);

    await userEvent.click(deleteConditionButtons().last());

    await pickEntityType('Article');
    await userEvent.fill(page.getByTestId('context-rule-max-assets'), '25');
    await saveRule();

    expect(await createdRule(server)).toMatchObject({
      alwaysInContext: true,
      entityType: EntityType.KNOWLEDGE_PAGE,
      fullyRendered: true,
      maxAssets: 25,
      name: 'Analytics articles',
    });

    await expect.element(ruleCard('Analytics articles')).toBeVisible();
    await expect
      .element(ruleCard('Analytics articles').getByText('Fully rendered'))
      .toBeVisible();
    await expect
      .element(ruleCard('Analytics articles').getByText('Always in context'))
      .toBeVisible();

    const budget = page.getByTestId('persona-context-character-budget');
    await userEvent.fill(budget, '175000');
    await userEvent.tab();

    await expect.poll(() => writesTo(server, 'PUT').length).toBe(1);

    expect(writesTo(server, 'PUT')[0].body).toMatchObject({
      cacheTtlMinutes: 30,
      characterBudget: 175000,
      enabled: true,
    });

    await userEvent.click(page.getByTestId('persona-context-enabled'));

    await expect.poll(() => writesTo(server, 'PUT').length).toBe(2);

    expect(writesTo(server, 'PUT')[1].body).toMatchObject({ enabled: false });
  });

  test('edits and deletes a persisted rule and returns to the empty state', async () => {
    const server = servePersonaContext([SEMANTIC_RULE]);
    await openPersonaContext();

    await userEvent.click(page.getByTestId('edit-context-rule'));

    await expect.element(heading()).toHaveTextContent('Edit Rule');

    await fillName('Certified semantic tables');
    await userEvent.click(page.getByTestId('context-rule-always-in-context'));
    await userEvent.click(page.getByTestId('context-rule-fully-rendered'));
    await saveRule();

    await expect
      .poll(() => writesTo(server, 'PUT', `/rules/${RULE_ID}`).length)
      .toBe(1);

    expect(writesTo(server, 'PUT', `/rules/${RULE_ID}`)[0].body).toMatchObject({
      alwaysInContext: true,
      fullyRendered: true,
      name: 'Certified semantic tables',
    });

    await expect
      .element(page.getByText('Certified semantic tables'))
      .toBeVisible();
    await expect
      .element(page.getByText('AI context rule saved.'))
      .toBeVisible();

    await userEvent.click(page.getByTestId('delete-context-rule'));
    await userEvent.click(
      page.getByTestId('delete-modal').getByTestId('confirm-button')
    );

    await expect
      .element(page.getByText('AI context rule deleted.'))
      .toBeVisible();

    await expect
      .element(page.getByText('No AI context rules yet'))
      .toBeVisible();
    await expect
      .element(page.getByTestId('persona-ai-context-settings-card'))
      .toHaveAttribute('data-disabled', 'true');

    await expect
      .poll(() => writesTo(server, 'DELETE', `/rules/${RULE_ID}`).length)
      .toBe(1);
  });

  test('rolls back the optimistic rule and toasts when the save fails', async () => {
    servePersonaContext([], { failWrites: true });
    await openPersonaContext();
    await openAddRule();
    await fillName('Doomed rule');
    await saveRule();

    await expect.element(page.getByText(/Injected failure/)).toBeVisible();
    await expect.element(heading()).toBeVisible();
    await expect.element(ruleCard('Doomed rule')).not.toBeInTheDocument();
  });

  test('surfaces the generating cache state and settles to fresh', async () => {
    servePersonaContext([], { resolveGenerating: true });
    await openPersonaContext();
    await openAddRule();
    await fillName('Kick off generation');
    await saveRule();

    const settings = page.getByTestId('persona-ai-context-settings-card');

    await expect
      .element(settings.getByText('generating', { exact: true }))
      .toBeVisible();
    await expect
      .element(settings.getByText('fresh', { exact: true }))
      .toBeVisible();
  });

  test('blocks saving a rule whose name already exists', async () => {
    const server = servePersonaContext([SEMANTIC_RULE]);
    await openPersonaContext();
    await openAddRule('add-context-rule');
    await fillName('Semantic layer tables');
    await saveRule();

    await expect.element(page.getByText('Name already exists')).toBeVisible();
    await expect.element(heading()).toBeVisible();

    expect(writesTo(server, 'POST', '/rules')).toHaveLength(0);
  });

  test('blocks saving a rule whose condition has no value entered', async () => {
    const server = servePersonaContext([]);
    await openPersonaContext();
    await openAddRule();
    await fillName('Unfinished filter');
    await startConditionWithoutValue();
    await saveRule();

    await expect
      .element(page.getByTestId('context-rule-filter-error'))
      .toHaveTextContent(
        'Finish or remove the unfinished condition before saving'
      );
    await expect.element(heading()).toBeVisible();

    await networkIdle();

    expect(writesTo(server, 'POST', '/rules')).toHaveLength(0);
  });

  test('saves a rule that has no filter conditions entered', async () => {
    const server = servePersonaContext([]);
    await openPersonaContext();
    await openAddRule();
    await fillName('Every table');
    await saveRule();

    expect(await createdRule(server)).toMatchObject({
      name: 'Every table',
      queryFilter: '',
    });
  });

  test('clears the filter error once the unfinished condition is removed', async () => {
    const server = servePersonaContext([]);
    await openPersonaContext();
    await openAddRule();
    await fillName('Recovered rule');
    await startConditionWithoutValue();
    await saveRule();

    await expect
      .element(page.getByTestId('context-rule-filter-error'))
      .toBeVisible();

    await userEvent.click(deleteConditionButtons().last());

    await expect
      .element(page.getByTestId('context-rule-filter-error'))
      .not.toBeInTheDocument();

    await saveRule();

    expect(await createdRule(server)).toMatchObject({ name: 'Recovered rule' });
  });

  test('Custom Properties filter sub-fields load instead of showing No data', async () => {
    servePersonaContext([]);
    worker.use(
      http.get('/api/v1/metadata/types/customProperties', () =>
        HttpResponse.json({
          table: [
            {
              name: 'pw-context-enum-prop',
              type: 'enum',
              customPropertyConfig: { config: ['option-a', 'option-b'] },
            },
          ],
        })
      )
    );
    await openPersonaContext();
    await openAddRule();
    await userEvent.click(page.getByTestId('add-context-condition'));
    await pickCondition(conditionField(), 'Custom Properties', {
      filter: true,
    });

    const property = page.getByTestId('advanced-search-field-select-1');
    const input = property.getByRole('combobox');
    await userEvent.click(input);
    await userEvent.keyboard('{ArrowDown}');

    await expect
      .element(page.getByRole('option', { name: 'pw-context-enum-prop' }))
      .toBeVisible();

    expect(
      page.getByRole('option', { name: 'No data' }).elements()
    ).toHaveLength(0);
  });

  test('fully-completed Service Is condition allows save', async () => {
    const server = servePersonaContext([]);
    worker.use(
      http.get('/api/v1/search/aggregate', ({ request }) =>
        new URL(request.url).searchParams.get('field') ===
        'service.displayName.keyword'
          ? HttpResponse.json({
              aggregations: {
                'sterms#service.displayName.keyword': {
                  buckets: [{ key: 'pw_mysql', doc_count: 1 }],
                },
              },
            })
          : undefined
      )
    );
    await openPersonaContext();
    await openAddRule();
    await fillName('service-is-regression-test');
    await userEvent.click(page.getByTestId('add-context-condition'));
    await pickCondition(conditionField(), 'Service', { filter: true });
    await pickCondition(conditionOperator(), 'Is');
    await pickCondition(
      page.getByTestId('advanced-search-value').first(),
      'pw_mysql',
      { filter: true }
    );
    await saveRule();

    expect(await createdRule(server)).toMatchObject({
      name: 'service-is-regression-test',
    });
    expect(
      page.getByTestId('context-rule-filter-error').elements()
    ).toHaveLength(0);
  });

  test('unchecking a section removes it from the save payload', async () => {
    const server = servePersonaContext([]);
    await openPersonaContext();
    await openAddRule();
    await fillName('sections-payload-test');
    await enablePreloading();

    const description = drawer().getByRole('checkbox', {
      name: 'Description',
    });

    await expect.element(description).toBeChecked();

    // A react-aria Checkbox: its input is hidden, so click its card.
    await userEvent.click(
      drawer()
        .getByCSS('label')
        .filter({ has: page.getByRole('checkbox', { name: 'Description' }) })
    );

    await expect.element(description).not.toBeChecked();

    await saveRule();

    expect((await createdRule(server)).sections ?? []).not.toContain(
      ContextSection.Description
    );

    await expect.element(ruleCard('sections-payload-test')).toBeVisible();
  });

  test('rule description is included in the save payload', async () => {
    const server = servePersonaContext([]);
    await openPersonaContext();
    await openAddRule();
    await fillName('description-payload-test');
    await userEvent.fill(
      page.getByTestId('context-rule-description').getByRole('textbox'),
      'Guides the AI toward operational metrics only'
    );
    await saveRule();

    expect((await createdRule(server)).description).toBe(
      'Guides the AI toward operational metrics only'
    );

    await expect.element(ruleCard('description-payload-test')).toBeVisible();
  });

  test('View in Explore links the selected entity type, and follows a change', async () => {
    servePersonaContext([]);
    await openPersonaContext();
    await openAddRule();

    await expect.element(page.getByText(/142 entities matched/)).toBeVisible();

    const explore = page.getByRole('link', { name: 'View in Explore' });

    await expect
      .element(explore)
      .toHaveAttribute('href', expect.stringMatching(/\/explore\/\?/));
    await expect
      .poll(() => quickFilterOf(explore))
      .toEqual(entityTypeQuickFilter(EntityType.TABLE));

    await pickEntityType('Glossary Term');

    await expect
      .poll(() => quickFilterOf(explore))
      .toEqual(entityTypeQuickFilter(EntityType.GLOSSARY_TERM));
  });

  test('closing the edit drawer without saving leaves the rule card unchanged', async () => {
    const server = servePersonaContext([
      { ...PROBE_RULE, name: 'Rule to keep unchanged' },
    ]);
    await openPersonaContext();
    await userEvent.click(page.getByTestId('edit-context-rule'));

    await expect.element(heading()).toHaveTextContent('Edit Rule');

    await fillName('This change must be discarded');
    await userEvent.keyboard('{Escape}');

    await expect.element(heading()).not.toBeInTheDocument();
    await expect.element(ruleCard('Rule to keep unchanged')).toBeVisible();

    expect(ruleCard('This change must be discarded').elements()).toHaveLength(
      0
    );
    expect(server.writes).toEqual([]);
  });

  test('rule card displays the matched asset count returned by the server', async () => {
    servePersonaContext([
      { ...PROBE_RULE, matchedCount: 57, name: 'Count display rule' },
    ]);
    await openPersonaContext();

    await expect
      .element(ruleCard('Count display rule'))
      .toHaveTextContent(/57.*matched/);
  });

  test('compound OR conditions are serialized into the save payload', async () => {
    const server = servePersonaContext([]);
    await openPersonaContext();
    await openAddRule();
    await fillName('or-compound-rule');

    await userEvent.click(page.getByTestId('add-context-condition'));

    await expect.poll(() => deleteConditionButtons().elements().length).toBe(2);

    await pickCondition(conditionField(), 'Description', { filter: true });
    await pickCondition(conditionOperator(), 'Contains');
    await userEvent.fill(textValue('first'), 'alpha');
    await userEvent.tab();

    // Both conditions go in before the conjunction flips to OR: flipping first
    // nests a new group, and the second value would land in the first row.
    await userEvent.click(page.getByTestId('add-context-condition'));

    await expect.poll(() => deleteConditionButtons().elements().length).toBe(3);
    // The new row's field settles on its default after mount and would reset a filter typed before then.
    await expect
      .element(conditionField('last').getByRole('combobox'))
      .toHaveValue('Owners');

    await pickCondition(conditionField('last'), 'Description', {
      filter: true,
    });
    await pickCondition(conditionOperator('last'), 'Contains');
    await userEvent.fill(textValue('last'), 'beta');
    await userEvent.tab();
    await userEvent.click(
      drawer().getByTestId('advanced-search-conjunction-or')
    );
    await saveRule();

    const rule = await createdRule(server);

    expect(rule.queryFilter).toContain('alpha');
    expect(rule.queryFilter).toContain('beta');

    await expect.element(ruleCard('or-compound-rule')).toBeVisible();
  });

  test('changing the entity type clears an unfinished filter and unblocks save', async () => {
    const server = servePersonaContext([]);
    await openPersonaContext();
    await openAddRule();
    await fillName('entity-type-switch-test');
    await startConditionWithoutValue();
    await saveRule();

    await expect
      .element(page.getByTestId('context-rule-filter-error'))
      .toBeVisible();

    await pickEntityType('Metric');

    await expect
      .element(page.getByTestId('context-rule-filter-error'))
      .not.toBeInTheDocument();

    await saveRule();

    expect(await createdRule(server)).toMatchObject({
      entityType: EntityType.METRIC,
      name: 'entity-type-switch-test',
      queryFilter: '',
    });
  });

  test('a complete Description Contains condition saves (#31564)', async () => {
    const server = servePersonaContext([]);
    await openPersonaContext();
    await openAddRule();
    await fillName('filter-regression-31564');
    await userEvent.click(page.getByTestId('add-context-condition'));
    await pickCondition(conditionField(), 'Description', { filter: true });
    await pickCondition(conditionOperator(), 'Contains');
    await userEvent.fill(textValue('first'), 'important data asset');
    await userEvent.tab();
    await saveRule();

    expect((await createdRule(server)).queryFilter).toContain(
      'important data asset'
    );
    expect(
      page.getByTestId('context-rule-filter-error').elements()
    ).toHaveLength(0);
  });

  test('max assets of a preloaded rule clamps to 1000 on blur', async () => {
    servePersonaContext([]);
    await openPersonaContext();
    await openAddRule();
    const maxAssets = page.getByTestId('context-rule-max-assets');

    await expect.element(maxAssets).toBeDisabled();

    await enablePreloading();

    await expect.element(maxAssets).toBeEnabled();

    await userEvent.fill(maxAssets, '9999');

    await expect.element(maxAssets).toHaveValue('9999');

    await userEvent.tab();

    await expect.element(maxAssets).toHaveValue('1000');
  });

  test('a preloaded rule toggles Always in context and Fully rendered', async () => {
    servePersonaContext([]);
    await openPersonaContext();
    await openAddRule();
    await enablePreloading();

    for (const testId of [
      'context-rule-always-in-context',
      'context-rule-fully-rendered',
    ]) {
      const toggle = page.getByTestId(testId).getByRole('switch');

      await expect.element(toggle).toBeEnabled();
      await expect.element(toggle).not.toBeChecked();

      (toggle.element() as HTMLElement).focus();
      await userEvent.keyboard(' ');

      await expect.element(toggle).toBeChecked();

      await userEvent.keyboard(' ');

      await expect.element(toggle).not.toBeChecked();
    }
  });
});
