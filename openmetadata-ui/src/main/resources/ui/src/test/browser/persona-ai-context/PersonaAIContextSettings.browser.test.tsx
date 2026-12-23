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
 * A persona's AI context page around its rules: the settings card (enabled,
 * budget, TTL, cache state, last error), the rule card summary, the compiled
 * document preview and the version history with restore. What the server
 * compiles and versions is PersonaAIContextIT's job.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, onTestFinished, test, vi } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { EntityType } from '../../../enums/entity.enum';
import {
  CacheState,
  ContextRule,
  ContextSection,
  PersonaContextDefinition,
} from '../../../generated/type/personaContextDefinition';
import { ADMIN_USER } from '../fixtures/user';
import { worker } from '../msw';
import { closeToastsAfterEach } from '../session';
import { suiteTimeout } from '../timeouts';
import {
  createDocument,
  MARKDOWN,
  openPersonaContext,
  PERSONA,
  PROBE_RULE,
  RULE_ID,
  servePersonaContext,
  writesTo,
} from './personaAIContext';

closeToastsAfterEach();

const SEMANTIC_RULE: ContextRule = {
  entityType: EntityType.TABLE,
  id: RULE_ID,
  matchedCount: 142,
  maxAssets: 50,
  name: 'Semantic layer tables',
  sections: [ContextSection.Description, ContextSection.Schema],
};

const definitionWith = (
  overrides: Partial<PersonaContextDefinition>
): PersonaContextDefinition => ({
  cacheState: CacheState.Fresh,
  cacheTtlMinutes: 30,
  characterBudget: 400000,
  enabled: true,
  rules: [PROBE_RULE],
  ...overrides,
});

const settingsCard = () => page.getByTestId('persona-ai-context-settings-card');
const previewModal = () => page.getByTestId('persona-context-preview-modal');
const ruleCard = (name: string) =>
  page.getByTestId('context-rule-card').filter({ hasText: name });

const openPreview = async () => {
  await userEvent.click(page.getByTestId('preview-persona-context'));

  await expect.element(previewModal()).toBeVisible();
};

/** A document with one rule section per table, a few hundred KB in all. */
const largeMarkdown = (tables: number) =>
  [
    '---',
    'persona: "Load Test"',
    '---',
    '# Persona context: Load Test',
    ...Array.from({ length: tables }, (_, i) =>
      [
        `## Rule: dataset group ${i}`,
        `### Table: warehouse.public.fact_events_${i}`,
        `One row per event for dataset ${i}. `.repeat(24),
      ].join('\n\n')
    ),
  ].join('\n\n');

/** A persona version snapshot as `/personas/{id}/versions` lists it. */
const snapshot = (version: number, rules: ContextRule[]) =>
  JSON.stringify({
    ...PERSONA,
    version,
    updatedAt: Date.now(),
    updatedBy: ADMIN_USER.name,
    contextDefinition: definitionWith({ rules }),
  });

describe('Persona AI context settings', suiteTimeout(300_000), () => {
  test('a rule with no filter reads as every asset of its type', async () => {
    servePersonaContext([
      { ...PROBE_RULE, name: 'Governed datasets', sections: [] },
    ]);
    await openPersonaContext();

    await expect
      .element(
        ruleCard('Governed datasets').getByText('All Tables', { exact: true })
      )
      .toBeVisible();
  });

  test('a rule card counts the conditions of its filter', async () => {
    const condition = (field: string, value: string) => ({
      type: 'rule',
      properties: {
        field,
        operator: 'select_any_in',
        value: [[value]],
        valueSrc: ['value'],
      },
    });
    servePersonaContext([
      {
        ...PROBE_RULE,
        name: 'Tagged and owned',
        filterJsonTree: JSON.stringify({
          type: 'group',
          properties: { conjunction: 'AND' },
          children1: {
            'aaaaaaaa-0000-4000-8000-000000000001': condition(
              'tags.tagFQN',
              'PII.Sensitive'
            ),
            'bbbbbbbb-0000-4000-8000-000000000002': condition(
              'owners.name',
              'alice'
            ),
          },
        }),
      },
    ]);
    await openPersonaContext();

    await expect
      .element(
        ruleCard('Tagged and owned').getByText('2 conditions', { exact: true })
      )
      .toBeVisible();
  });

  test.each([
    [CacheState.Stale, undefined],
    [CacheState.Failed, 'Query timed out after 30 s'],
    [CacheState.Fresh, 'Generation failed: token budget exceeded'],
  ])(
    'the settings card shows the %s cache state and the last error',
    async (cacheState, lastError) => {
      servePersonaContext([PROBE_RULE], {
        getDefinition: definitionWith({ cacheState, lastError }),
      });
      await openPersonaContext();

      await expect
        .element(
          settingsCard().getByText(cacheState.toLowerCase(), { exact: true })
        )
        .toBeVisible();

      if (lastError) {
        await expect.element(settingsCard().getByText(lastError)).toBeVisible();
      }
    }
  );

  test('the enabled switch turns back on when the update fails', async () => {
    const server = servePersonaContext([SEMANTIC_RULE], { failWrites: true });
    await openPersonaContext();
    const toggle = page
      .getByTestId('persona-context-enabled')
      .getByRole('switch');

    await expect.element(toggle).toBeChecked();

    await userEvent.click(page.getByTestId('persona-context-enabled'));

    await expect.element(page.getByText(/Injected failure/)).toBeVisible();
    await expect.element(toggle).toBeChecked();

    expect(writesTo(server, 'PUT')[0].body).toMatchObject({ enabled: false });
  });

  test('the budget and TTL can be cleared, and save the new value on blur', async () => {
    const server = servePersonaContext([SEMANTIC_RULE]);
    await openPersonaContext();
    const budget = page.getByTestId('persona-context-character-budget');
    const ttl = page.getByTestId('persona-context-cache-ttl');

    await userEvent.clear(budget);

    await expect.element(budget).toHaveValue('');

    await userEvent.fill(budget, '250000');
    await userEvent.tab();

    await expect.poll(() => writesTo(server, 'PUT').length).toBe(1);

    expect(writesTo(server, 'PUT')[0].body).toMatchObject({
      characterBudget: 250000,
    });

    await userEvent.clear(ttl);

    await expect.element(ttl).toHaveValue('');

    await userEvent.fill(ttl, '45');
    await userEvent.tab();

    await expect.poll(() => writesTo(server, 'PUT').length).toBe(2);

    expect(writesTo(server, 'PUT')[1].body).toMatchObject({
      cacheTtlMinutes: 45,
    });
  });

  test('previews the document rendered and raw, copies and refreshes it', async () => {
    const writeText = vi
      .spyOn(navigator.clipboard, 'writeText')
      .mockResolvedValue(undefined);
    onTestFinished(() => writeText.mockRestore());
    const server = servePersonaContext([SEMANTIC_RULE]);
    await openPersonaContext();
    await openPreview();

    await expect
      .element(previewModal().getByText('1 entities included'))
      .toBeVisible();
    await expect
      .element(
        page.getByRole('heading', {
          name: 'Persona context: Business Analyst',
        })
      )
      .toBeVisible();

    await userEvent.click(page.getByTestId('persona-context-preview-raw'));

    await expect
      .element(page.getByTestId('persona-context-raw-document'))
      .toHaveTextContent('ecommerce.public.semantic.dim_customer');

    await userEvent.click(page.getByTestId('persona-context-preview-rendered'));

    await expect
      .element(page.getByTestId('persona-context-raw-document'))
      .not.toBeInTheDocument();

    // "Copied" resets after 1.2 s; a slow run checked after it had gone. Hold
    // the reset timer until the label is asserted, then let it run. Restored in
    // finally, not onTestFinished: that runs after afterEach, whose cleanup would
    // otherwise run on a frozen clock when an assertion here fails.
    const copy = page.getByTestId('copy-persona-context');
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
    try {
      await userEvent.click(copy);

      await expect.poll(() => writeText.mock.calls[0]?.[0]).toBe(MARKDOWN);
      await expect.element(copy).toHaveTextContent('Copied');

      vi.advanceTimersByTime(1_200);
    } finally {
      vi.useRealTimers();
    }

    await expect.element(copy).toHaveTextContent('Copy');

    const refreshes = server.refreshes();
    await userEvent.click(page.getByTestId('refresh-persona-context'));

    await expect.poll(server.refreshes).toBe(refreshes + 1);
    await expect
      .element(previewModal().getByText('fresh', { exact: true }))
      .toBeVisible();

    expect(server.documentReads()).toBe(1);
  });

  test('a large document opens, and its raw view shows it in full', async () => {
    const markdown = largeMarkdown(350);
    servePersonaContext([SEMANTIC_RULE], {
      document: () => ({
        ...createDocument(markdown),
        entitiesIncluded: 350,
        truncated: true,
        truncatedCount: 141,
      }),
    });
    await openPersonaContext();
    await openPreview();

    await expect
      .element(
        page.getByRole('heading', { name: 'Persona context: Load Test' })
      )
      .toBeVisible();
    await expect
      .element(previewModal().getByText('141 truncated'))
      .toBeVisible();

    await userEvent.click(page.getByTestId('persona-context-preview-raw'));

    await expect
      .element(page.getByTestId('persona-context-raw-document'))
      .toHaveTextContent('warehouse.public.fact_events_349');
  });

  test('a failed document load offers Try Again, which loads it', async () => {
    const server = servePersonaContext([SEMANTIC_RULE], {
      document: (read) =>
        read === 1
          ? HttpResponse.json({ message: 'boom' }, { status: 500 })
          : createDocument(),
    });
    await openPersonaContext();
    await openPreview();
    await userEvent.click(page.getByRole('button', { name: 'Try Again' }));

    await expect
      .element(previewModal().getByText('1 entities included'))
      .toBeVisible();

    expect(server.documentReads()).toBe(2);
  });

  test('the preview closes from its Close button', async () => {
    servePersonaContext([PROBE_RULE]);
    await openPersonaContext();
    await openPreview();
    await userEvent.click(
      previewModal().getByRole('button', { name: 'Close' })
    );

    await expect.element(previewModal()).not.toBeInTheDocument();
  });

  test('version history lists the changes and restores an earlier version', async () => {
    const restored = { ...SEMANTIC_RULE, name: 'Version history probe rule' };
    const server = servePersonaContext([restored], {
      versions: [snapshot(0.2, [restored]), snapshot(0.1, [])],
    });
    // Each entry shows who made it.
    worker.use(
      http.get(`/api/v1/users/name/${ADMIN_USER.name}`, () =>
        HttpResponse.json(ADMIN_USER)
      )
    );
    await openPersonaContext();
    await userEvent.click(page.getByTestId('persona-context-version'));
    const history = page.getByTestId('persona-context-version-history');

    await expect
      .element(page.getByTestId('version-selector-v0.2'))
      .toBeVisible();
    await expect.element(history.getByText('Current')).not.toBeInTheDocument();
    // The page narrows beside the fixed history overlay instead of running under it.
    await expect
      .element(page.getByTestId('context-center-ai-context-detail-page'))
      .toHaveClass('version-data');
    await expect
      .element(page.getByTestId('version-selector-v0.2'))
      .toBeVisible();
    await expect
      .element(history.getByText("Rule 'Version history probe rule' added"))
      .toBeVisible();

    await userEvent.click(page.getByTestId('restore-version-0.1'));
    await userEvent.click(page.getByTestId('confirm-restore-version'));

    await expect
      .element(page.getByTestId('empty-add-context-rule'))
      .toBeVisible();

    const patch = server.writes.find((w) => w.method === 'PATCH');

    expect(patch?.body).toEqual([
      {
        op: 'add',
        path: '/contextDefinition',
        value: expect.objectContaining({ rules: [] }),
      },
    ]);
    expect(server.refreshes()).toBe(1);
  });

  test('an empty version history says so', async () => {
    servePersonaContext([SEMANTIC_RULE], { versions: [] });
    await openPersonaContext();
    await userEvent.click(page.getByTestId('persona-context-version'));

    await expect
      .element(
        page
          .getByTestId('persona-context-version-history')
          .getByText('No version history yet')
      )
      .toBeVisible();
  });
});
