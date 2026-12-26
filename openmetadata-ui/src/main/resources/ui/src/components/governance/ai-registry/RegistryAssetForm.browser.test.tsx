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
import { ToastProvider } from '@openmetadata/ui-core-components';
import { applyPatch, type Operation as PatchOperation } from 'fast-json-patch';
import { http, HttpResponse } from 'msw';
import { describe, expect, it, vi } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { EntityStatus } from '../../../generated/entity/ai/aiSkill';
import { Operation } from '../../../generated/entity/policies/policy';
import { useAppModeStore } from '../../../hooks/useAppMode';
import { named } from '../../../test/browser/fixtures/entities';
import {
  DATA_CONSUMER,
  servePersona,
} from '../../../test/browser/fixtures/personas';
import { serveConcurrentApprovalTasks } from '../../../test/browser/fixtures/registryReviewTasks';
import { worker } from '../../../test/browser/msw';
import { currentUrl, renderApp } from '../../../test/browser/renderWithApp';
import { suiteTimeout } from '../../../test/browser/timeouts';
import { AIRegistryAssetForm } from '../../AIRegistry/AIRegistryAssetForm';
import RegistryAssetActions from './RegistryAssetActions';
import RegistryAssetForm from './RegistryAssetForm';

// Basics checks the name against the catalog; a 404 means it is free.
const serveFreeName = (collection: string) =>
  http.get(`/api/v1/${collection}/name/:fqn`, () =>
    HttpResponse.json({ message: 'Not found' }, { status: 404 })
  );

const next = () => page.getByRole('button', { name: 'Continue', exact: true });

const openSection = (name: string) =>
  page.getByRole('button', { name: new RegExp(`^${name}`) }).click();

// Escape with no list open closes the dialog (and asks to discard), so only close a list that is still open.
const closeList = async () => {
  if (page.getByRole('combobox', { expanded: true }).elements().length) {
    await userEvent.keyboard('{Escape}');
  }
};

const pick = async (field: string, option: RegExp) => {
  await page.getByRole('combobox', { name: field }).click();
  await page.getByRole('option', { name: option }).click();
  await closeList();
};

describe('AI registry intake', suiteTimeout(120_000), () => {
  it('requires the prompt and lets a creator save a draft without reviewers', async () => {
    const saves: unknown[] = [];
    const onSaved = vi.fn();
    worker.use(
      serveFreeName('promptTemplates'),
      http.post('/api/v1/promptTemplates', async ({ request }) => {
        saves.push(await request.json());

        return HttpResponse.json(
          {
            id: 'prompt-id',
            name: 'customer_response',
            templateContent: '{{response}}',
          },
          { status: 201 }
        );
      })
    );
    await renderApp('/ai-registry', undefined, {
      router: (
        <AIRegistryAssetForm
          assetType="promptTemplate"
          onClose={() => undefined}
          onSuccess={onSaved}
        />
      ),
    });
    await page
      .getByRole('textbox', { name: 'Name', exact: true })
      .fill('Customer response');

    await expect
      .element(page.getByText('ID: customer_response', { exact: true }))
      .toBeVisible();

    await next().click();
    await next().click();

    await expect
      .element(page.getByText('Prompt is required', { exact: true }))
      .toBeVisible();

    await page.getByRole('textbox', { name: 'Prompt' }).fill('{{response}}');
    await next().click();

    await expect
      .element(page.getByText('Customer response', { exact: true }))
      .toBeVisible();
    await expect
      .element(page.getByRole('textbox', { name: 'Name', exact: true }))
      .not.toBeInTheDocument();

    await page.getByRole('button', { name: 'Submit for review' }).click();

    await expect
      .element(page.getByText('Reviewers is required', { exact: true }))
      .toBeVisible();

    await page
      .getByRole('textbox', { name: 'Note for the reviewers' })
      .fill('Send only if submitted.');
    await page.getByRole('button', { name: 'Save as draft' }).click();

    await expect.poll(() => onSaved.mock.calls.length).toBe(1);
    expect(onSaved).toHaveBeenCalledWith(
      'promptTemplate',
      expect.objectContaining({ id: 'prompt-id', name: 'customer_response' })
    );
    expect(saves).toEqual([
      {
        name: 'customer_response',
        displayName: 'Customer response',
        templateContent: '{{response}}',
        variables: [{ name: 'response', required: true }],
      },
    ]);
  });

  it('keeps source controls reachable at phone width and lets the creator assign a reviewer on Review', async () => {
    await page.viewport(390, 667);
    try {
      const reviewer = {
        id: 'r1',
        name: 'reviewer',
        fullyQualifiedName: 'reviewer',
        displayName: 'Registry reviewer',
        entityType: 'user',
      };
      worker.use(
        serveFreeName('aiSkills'),
        http.get('/api/v1/search/query', () =>
          HttpResponse.json({
            hits: { total: { value: 1 }, hits: [{ _source: reviewer }] },
          })
        )
      );
      await renderApp('/ai-registry', undefined, {
        router: (
          <RegistryAssetForm
            type="aiSkill"
            onClose={vi.fn()}
            onSaved={vi.fn()}
          />
        ),
      });
      await page
        .getByRole('textbox', { name: 'Name', exact: true })
        .fill('contract-triage');
      await next().click();

      await expect
        .element(page.getByRole('textbox', { name: 'Repository' }))
        .not.toBeInTheDocument();

      const git = page.getByRole('radio', { name: 'Git repository' });
      await git.click();

      await expect.element(git).toBeChecked();

      await page
        .getByRole('textbox', { name: 'Repository' })
        .fill('https://example.org/contracts/');
      await page.getByRole('textbox', { name: 'Folder' }).fill('/triage/');
      await page
        .getByRole('textbox', { name: 'Branch, tag, or revision' })
        .fill('v2');
      await page
        .getByRole('textbox', { name: 'Instructions' })
        .fill('Read the contract.');
      await openSection('More details');
      const tools = page.getByRole('combobox', { name: 'Allowed tools' });
      await tools.fill('search_metadata');
      await userEvent.keyboard('{Enter}');
      await tools.fill('run_query');
      await userEvent.keyboard('{Enter}');
      await next().click();

      await expect
        .element(
          page.getByText('https://example.org/contracts/triage/ @ v2', {
            exact: true,
          })
        )
        .toBeVisible();
      await expect
        .element(page.getByText('search_metadata, run_query', { exact: true }))
        .toBeVisible();
      await expect
        .element(page.getByText('contract-triage', { exact: true }))
        .toBeVisible();

      const submit = page.getByRole('button', { name: 'Submit for review' });
      await submit.click();

      await expect
        .element(page.getByText('Reviewers is required', { exact: true }))
        .toBeVisible();
      expect(
        submit.element().getBoundingClientRect().right
      ).toBeLessThanOrEqual(window.innerWidth);
      expect(
        submit.element().getBoundingClientRect().bottom
      ).toBeLessThanOrEqual(window.innerHeight);

      await pick('Reviewers', /Registry reviewer/);

      await expect
        .element(page.getByText('Reviewers is required', { exact: true }))
        .not.toBeInTheDocument();

      await page.getByRole('button', { name: 'Back', exact: true }).click();

      await expect
        .element(page.getByRole('textbox', { name: 'Repository' }))
        .toHaveValue('https://example.org/contracts/');
    } finally {
      await page.viewport(1440, 900);
    }
  });

  it('offers data products of the chosen domain and shows why the server refused the asset', async () => {
    const domain = {
      id: 'automotive-id',
      name: 'automotive',
      fullyQualifiedName: 'automotive',
      displayName: 'Automotive Market',
      entityType: 'domain',
    };
    const product = {
      id: 'orders-id',
      name: 'orders',
      fullyQualifiedName: 'orders',
      displayName: 'Sales Order 360',
      entityType: 'dataProduct',
    };
    const productFilters: string[] = [];
    let answerDomainSearch = () => {};
    const domainSearchAnswered = new Promise<void>((resolve) => {
      answerDomainSearch = resolve;
    });
    const refusal = 'Rule [Data Product Domain Validation] validation failed';
    worker.use(
      serveFreeName('promptTemplates'),
      http.get('/api/v1/system/settings/entityRulesSettings/*', () =>
        HttpResponse.json([
          {
            name: 'Data Product Domain Validation',
            description: '',
            rule: '{"validateDataProductDomainMatch":[{"var":"dataProducts"},{"var":"domains"}]}',
            enabled: true,
            ignoredEntities: [],
            provider: 'system',
          },
        ])
      ),
      http.get('/api/v1/search/query', async ({ request }) => {
        const params = new URL(request.url).searchParams;
        const searchesProducts = params.get('index') === 'dataProduct';
        if (searchesProducts) {
          productFilters.push(params.get('query_filter') ?? '');
        } else {
          await domainSearchAnswered;
        }

        return HttpResponse.json({
          hits: {
            total: { value: 1 },
            hits: [{ _source: searchesProducts ? product : domain }],
          },
        });
      }),
      http.post('/api/v1/promptTemplates', () =>
        HttpResponse.json(
          { message: refusal, errorType: 'RULE_VIOLATION' },
          { status: 400 }
        )
      )
    );
    await renderApp('/ai-registry', undefined, {
      router: (
        <>
          <RegistryAssetForm
            type="promptTemplate"
            onClose={vi.fn()}
            onSaved={vi.fn()}
          />
          <ToastProvider />
        </>
      ),
    });
    await page
      .getByRole('textbox', { name: 'Name', exact: true })
      .fill('orders-prompt');
    const products = page.getByRole('combobox', { name: 'Data Products' });

    await expect
      .element(products)
      .toHaveAttribute('placeholder', 'Select a domain to add data product.');

    await page.getByRole('combobox', { name: 'Domains' }).click();

    await expect
      .element(page.getByRole('status').filter({ hasText: 'Loading' }))
      .toBeVisible();

    answerDomainSearch();
    await page.getByRole('option', { name: /Automotive Market/ }).click();
    await closeList();
    await pick('Data Products', /Sales Order 360/);

    const selected = page.getByText('Sales Order 360', { exact: true });

    await expect.element(selected).toBeVisible();

    await page
      .getByRole('button', { name: /remove/i })
      .first()
      .click();
    await closeList();

    await expect.element(selected).not.toBeInTheDocument();

    await pick('Domains', /Automotive Market/);

    expect(productFilters.length).toBeGreaterThan(0);
    expect(
      productFilters.every((filter) => filter.includes('"automotive"'))
    ).toBe(true);

    await next().click();
    await page.getByRole('textbox', { name: 'Prompt' }).fill('Hi');
    await next().click();
    await page.getByRole('button', { name: 'Save as draft' }).click();

    await expect.element(page.getByText(refusal)).toBeVisible();
  });

  it('edits template text with a version precondition and leaves the remaining metadata intact', async () => {
    const original = {
      id: 'prompt-id',
      name: 'existing',
      templateContent: 'Before',
      systemPrompt: 'Keep this',
      version: 1,
    };
    const updates: unknown[] = [];
    const onSaved = vi.fn();
    worker.use(
      http.patch('/api/v1/promptTemplates/prompt-id', async ({ request }) => {
        updates.push({
          patch: await request.json(),
          version: request.headers.get('if-match'),
        });

        return HttpResponse.json({ ...original, templateContent: 'After' });
      })
    );
    await renderApp('/ai-registry', undefined, {
      router: (
        <RegistryAssetForm
          asset={original}
          type="promptTemplate"
          onClose={() => undefined}
          onSaved={onSaved}
        />
      ),
    });

    await expect
      .element(page.getByRole('textbox', { name: 'Name', exact: true }))
      .toHaveValue('existing');
    await expect
      .element(page.getByText('ID: existing', { exact: true }))
      .toBeVisible();

    await next().click();
    await page.getByRole('textbox', { name: 'Prompt' }).fill('After');
    await next().click();
    await page.getByRole('button', { name: 'Save', exact: true }).click();

    await expect.poll(() => onSaved.mock.calls.length).toBe(1);
    expect(updates).toEqual([
      {
        patch: [{ op: 'replace', path: '/templateContent', value: 'After' }],
        version: 'W/"1.0"',
      },
    ]);
  });

  it('retries the review request for the saved asset if submission fails', async () => {
    const reviewer = {
      id: 'reviewer-id',
      name: 'reviewer',
      displayName: 'AI reviewer',
      fullyQualifiedName: 'reviewer',
      entityType: 'user',
    };
    const loader = {
      id: 'app-id',
      name: 'agent',
      fullyQualifiedName: 'agent',
      entityType: 'aiApplication',
    };
    const table = {
      id: 'table-id',
      name: 'orders',
      fullyQualifiedName: 'sales.orders',
      entityType: 'table',
    };
    const creates: unknown[] = [];
    const submissions: unknown[] = [];
    const note = 'Scope is limited to the pilot.\nReview before rollout.';
    const onSaved = vi.fn();
    worker.use(
      serveFreeName('aiSkills'),
      http.get('/api/v1/search/query', ({ request }) => {
        const params = new URL(request.url).searchParams;
        const sources: Record<string, object> = {
          aiApplication: loader,
          dataAsset: table,
        };
        const source = sources[params.get('index') ?? ''] ?? reviewer;

        return HttpResponse.json({
          hits: { total: { value: 1 }, hits: [{ _source: source }] },
        });
      }),
      http.post('/api/v1/aiSkills', async ({ request }) => {
        const payload = await request.json();
        creates.push(payload);

        return HttpResponse.json(
          { ...(payload as object), id: 'skill-id' },
          { status: 201 }
        );
      }),
      http.post(
        '/api/v1/aiGovernance/aiSkill/skill-id/submitForReview',
        async ({ request }) => {
          submissions.push(await request.json());

          return submissions.length === 1
            ? HttpResponse.json({ message: 'Try again' }, { status: 503 })
            : HttpResponse.json(
                {
                  id: 'skill-id',
                  name: 'triage_skill',
                  displayName: 'Triage Skill',
                  entityStatus: 'Draft',
                },
                { status: 202 }
              );
        }
      )
    );
    await renderApp('/ai-registry', undefined, {
      router: (
        <RegistryAssetForm
          type="aiSkill"
          onClose={() => undefined}
          onSaved={onSaved}
        />
      ),
    });
    await page
      .getByRole('textbox', { name: 'Name', exact: true })
      .fill('Triage Skill');
    await pick('Owners', /AI reviewer/);
    await next().click();
    await page
      .getByRole('textbox', { name: 'Instructions' })
      .fill('Inspect the dataset.');
    await openSection('More details');
    await pick('Used by', /agent/);
    await pick('Data Assets', /orders/);
    await next().click();

    for (const value of ['AI reviewer', 'Triage Skill', 'orders', 'agent']) {
      await expect
        .element(page.getByText(value, { exact: true }))
        .toBeVisible();
    }

    await pick('Reviewers', /AI reviewer/);
    await page
      .getByRole('textbox', { name: 'Note for the reviewers' })
      .fill(note);
    await page.getByRole('button', { name: 'Submit for review' }).click();

    await expect
      .element(page.getByText(/We could not send it for review/))
      .toBeVisible();

    await page.getByRole('button', { name: 'Try Again' }).click();

    await expect
      .element(page.getByText('Sent for review', { exact: true }))
      .toBeVisible();
    await expect
      .element(page.getByRole('button', { name: 'View AI skill' }))
      .toBeVisible();
    expect(onSaved).toHaveBeenCalledTimes(1);
    expect(onSaved).toHaveBeenCalledWith(
      'aiSkill',
      expect.objectContaining({ id: 'skill-id', entityStatus: 'Draft' })
    );
    expect(creates).toEqual([
      expect.objectContaining({
        name: 'triage_skill',
        displayName: 'Triage Skill',
        usedByAgents: [
          expect.objectContaining({ id: 'app-id', type: 'aiApplication' }),
        ],
        dataSources: [
          expect.objectContaining({ id: 'table-id', type: 'table' }),
        ],
      }),
    ]);
    expect(submissions).toEqual([{ comment: note }, { comment: note }]);
    expect(JSON.stringify(creates)).not.toContain(note);
  });

  it.each([
    {
      type: 'llmModel' as const,
      collection: 'llmModels',
      serviceType: 'llmService',
      label: 'LLM service',
      specific: { baseModel: 'base-v1', modelType: 'BaseModel' },
    },
    {
      type: 'mcpServer' as const,
      collection: 'mcpServers',
      serviceType: 'mcpService',
      label: 'MCP service',
      specific: { serverType: 'Database' },
    },
  ])(
    'registers a $type under the selected catalog service',
    async ({ type, collection, serviceType, label, specific }) => {
      const onSaved = vi.fn();
      const service = {
        id: 'service-id',
        name: 'platform',
        fullyQualifiedName: 'platform',
        entityType: serviceType,
      };
      const bodies: unknown[] = [];
      worker.use(
        http.get('/api/v1/search/query', () =>
          HttpResponse.json({
            hits: { total: { value: 1 }, hits: [{ _source: service }] },
          })
        ),
        http.post(`/api/v1/${collection}`, async ({ request }) => {
          bodies.push(await request.json());

          return HttpResponse.json(
            { id: 'asset-id', name: 'sample' },
            { status: 201 }
          );
        })
      );
      await renderApp('/ai-registry', undefined, {
        router: (
          <RegistryAssetForm
            type={type}
            onClose={() => undefined}
            onSaved={onSaved}
          />
        ),
      });
      await page
        .getByRole('textbox', { name: 'Name', exact: true })
        .fill('sample');
      await next().click();
      await page.getByRole('combobox', { name: label }).click();
      await page.getByRole('option', { name: /platform/ }).click();
      if (type === 'llmModel') {
        await page.getByRole('textbox', { name: 'Base Model' }).fill('base-v1');
      } else {
        await page.getByRole('button', { name: /Server type/ }).click();
        await page
          .getByRole('option', { name: 'Database', exact: true })
          .click();
      }
      await next().click();
      await page.getByRole('button', { name: 'Save as draft' }).click();

      await expect.poll(() => onSaved.mock.calls.length).toBe(1);
      expect(bodies).toEqual([
        {
          name: 'sample',
          displayName: 'sample',
          service: 'platform',
          ...specific,
        },
      ]);
    }
  );

  it('keeps an application subtype and its presentation in sync without losing identity', async () => {
    worker.use(serveFreeName('aiApplications'));
    await renderApp('/ai-registry', undefined, {
      router: (
        <RegistryAssetForm
          type="aiApplication"
          onClose={vi.fn()}
          onSaved={vi.fn()}
        />
      ),
    });
    await page
      .getByRole('textbox', { name: 'Name', exact: true })
      .fill('copilot');
    const assetType = page.getByRole('button', { name: /Asset Type/ });
    const subtype = page.getByRole('button', { name: /Application type/ });
    await subtype.click();
    await page.getByRole('option', { name: 'Agent', exact: true }).click();

    await expect.element(assetType).toHaveTextContent('Agent');
    await expect
      .element(page.getByRole('heading', { name: 'Add agent' }))
      .toBeVisible();
    await expect.element(subtype).not.toBeInTheDocument();

    await assetType.click();
    await page
      .getByRole('option', { name: 'Application', exact: true })
      .click();
    await subtype.click();
    await page.getByRole('option', { name: 'Copilot', exact: true }).click();

    await expect.element(assetType).toHaveTextContent('Application');
    await expect
      .element(page.getByRole('heading', { name: 'Add application' }))
      .toBeVisible();

    await next().click();

    await expect
      .element(page.getByRole('combobox', { name: 'Primary model' }))
      .toBeVisible();

    await page.getByRole('button', { name: 'Back' }).click();

    await expect
      .element(page.getByRole('textbox', { name: 'Name', exact: true }))
      .toHaveValue('copilot');
    await expect.element(subtype).toHaveTextContent('Copilot');
  });

  it('registers an agent as an application subtype through the application collection', async () => {
    const onSaved = vi.fn();
    const bodies: unknown[] = [];
    worker.use(
      serveFreeName('aiApplications'),
      http.post('/api/v1/aiApplications', async ({ request }) => {
        bodies.push(await request.json());

        return HttpResponse.json(
          { id: 'app-id', name: 'assistant', applicationType: 'Agent' },
          { status: 201 }
        );
      })
    );
    await renderApp('/ai-registry', undefined, {
      router: (
        <RegistryAssetForm
          type="aiApplication"
          onClose={() => undefined}
          onSaved={onSaved}
        />
      ),
    });
    await page
      .getByRole('textbox', { name: 'Name', exact: true })
      .fill('assistant');
    await page.getByRole('button', { name: /Asset Type/ }).click();
    await page.getByRole('option', { name: 'Agent', exact: true }).click();
    for (const field of [
      page.getByRole('combobox', { name: 'Primary model' }),
      page.getByRole('switch', { name: /Uses personal data/ }),
      page.getByRole('button', { name: 'Save as draft' }),
    ]) {
      await next().click();

      await expect.element(field).toBeVisible();
    }
    await page.getByRole('button', { name: 'Save as draft' }).click();

    await expect.poll(() => onSaved.mock.calls.length).toBe(1);
    expect(bodies).toEqual([
      { name: 'assistant', displayName: 'assistant', applicationType: 'Agent' },
    ]);
  });

  it('lets a reviewer editor repair an in-review asset without repeating registration', async () => {
    const persona = {
      ...DATA_CONSUMER,
      allowed: [Operation.ViewAll],
      allowedOn: { promptTemplate: [Operation.EditReviewers] },
    };
    servePersona(persona);
    const reviewer = {
      id: 'reviewer-id',
      name: 'reviewer',
      fullyQualifiedName: 'reviewer',
      type: 'user',
    };
    const initial = {
      id: 'pending-id',
      name: 'legacy',
      fullyQualifiedName: 'legacy',
      templateContent: 'Keep this content',
      entityStatus: 'In Review',
      reviewers: [],
      version: 1.1,
    };
    let stored = initial;
    let creates = 0;
    const patches: PatchOperation[][] = [];
    worker.use(
      http.get('/api/v1/promptTemplates/name/legacy', () =>
        HttpResponse.json(stored)
      ),
      http.get('/api/v1/search/query', () =>
        HttpResponse.json({
          hits: {
            total: { value: 1 },
            hits: [{ _source: { ...reviewer, entityType: 'user' } }],
          },
        })
      ),
      http.post('/api/v1/promptTemplates', () => {
        creates++;

        return HttpResponse.json(
          { message: 'Already exists' },
          { status: 409 }
        );
      }),
      http.patch('/api/v1/promptTemplates/pending-id', async ({ request }) => {
        const patch = (await request.json()) as PatchOperation[];
        patches.push(patch);
        if (patches.length === 1) {
          return HttpResponse.json({ message: 'Try again' }, { status: 503 });
        }
        stored = applyPatch(stored, patch, false, false).newDocument;

        return HttpResponse.json(stored);
      })
    );
    await renderApp('/ai-registry/promptTemplate/legacy', persona.user);
    await page.getByRole('button', { name: 'Actions', exact: true }).click();
    const edit = page.getByRole('menuitem', { name: 'Edit', exact: true });

    await expect.element(edit).toBeVisible();

    await edit.click();
    const form = page.getByRole('dialog');

    await expect
      .element(form.getByRole('textbox', { name: 'Name', exact: true }))
      .toBeDisabled();

    const proceed = form.getByRole('button', { name: 'Continue', exact: true });
    await proceed.click();

    await expect
      .element(form.getByRole('textbox', { name: 'Prompt' }))
      .toBeDisabled();

    await proceed.click();
    await form.getByRole('combobox', { name: 'Reviewers' }).click();
    const option = page.getByRole('option', { name: /reviewer/ });

    await expect.element(option).toBeVisible();

    await option.click();
    await userEvent.keyboard('{Escape}');
    const save = form.getByRole('button', { name: 'Save', exact: true });
    await save.click();

    await expect.poll(() => patches.length).toBe(1);

    await save.click();

    await expect.element(form).not.toBeInTheDocument();
    expect(stored).toEqual({ ...initial, reviewers: [reviewer] });
    expect(patches).toHaveLength(2);
    expect(patches[0]).toEqual(patches[1]);
    expect(creates).toBe(0);
    expect(currentUrl()).toBe('/ai-registry/promptTemplate/legacy');
  });

  it.each(['ai', 'default'])(
    'opens the registry review when the skill also has a held metadata edit in %s mode',
    async (mode) => {
      const previousMode = useAppModeStore.getState().currentMode;
      useAppModeStore.getState().setMode(mode);
      try {
        const skill = {
          ...named('skill', 1),
          instructions: 'Review the documentation.',
          entityStatus: EntityStatus.InReview,
        };
        const { registryTask } = serveConcurrentApprovalTasks({
          id: skill.id,
          type: 'aiSkill',
        });
        await renderApp('/ai-registry', undefined, {
          router: (
            <RegistryAssetActions
              asset={skill}
              type="aiSkill"
              onEdit={vi.fn()}
              onSaved={vi.fn()}
            />
          ),
        });
        await page.getByRole('link', { name: 'Review', exact: true }).click();

        await expect
          .poll(currentUrl)
          .toBe(
            `/ai-registry/aiSkill/${skill.fullyQualifiedName}/activity_feed/tasks?taskId=${registryTask.id}`
          );
      } finally {
        useAppModeStore.getState().setMode(previousMode);
      }
    }
  );
});
