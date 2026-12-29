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
import { http, HttpResponse, JsonBodyType } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { EntityType } from '../../../enums/entity.enum';
import { worker } from '../../../test/browser/msw';
import { renderWithApp } from '../../../test/browser/renderWithApp';
import { scaled } from '../../../test/browser/timeouts';
import EntityPopOverCard from './EntityPopOverCard';

const NOW = Date.now();
const DAY_MS = 24 * 60 * 60_000;
// Long enough to clamp, which is when the card would offer View more.
const LONG_DESCRIPTION =
  'Answers questions about the shop data for the support team. '.repeat(6);
const ref = (type: string, name: string) => ({
  id: `7b2f0c2e-4b0e-4c55-9a51-${name.padStart(12, '0').slice(-12)}`,
  type,
  name,
  fullyQualifiedName: name,
});

/** Records each request's query string. */
const serve = (route: string, body: JsonBodyType) => {
  const requests: URLSearchParams[] = [];

  worker.use(
    http.get(route, ({ request }) => {
      requests.push(new URL(request.url).searchParams);

      return HttpResponse.json(body);
    })
  );

  return requests;
};

const openCard = async (type: string, fqn: string) => {
  renderWithApp(
    <EntityPopOverCard entityFQN={fqn} entityType={type}>
      <a href="#entity">{fqn}</a>
    </EntityPopOverCard>,
    { url: '/', path: '/' }
  );
  await userEvent.hover(page.getByRole('link', { name: fqn }));

  await expect
    .element(page.getByTestId('context-card'), { timeout: scaled(5_000) })
    .toBeVisible();
};

const expectTitle = (title: string) =>
  expect
    .element(page.getByTestId('context-card-title'))
    .toHaveTextContent(title);

/** Each entry is `Label:value`; the card draws the two in separate spans. */
const expectPills = async (pills: string[]) => {
  for (const text of pills.flatMap((pill) => pill.split(':'))) {
    await expect
      .element(page.getByTestId('context-card-pills'))
      .toHaveTextContent(text);
  }
};

const expectNoPills = () =>
  expect
    .element(page.getByTestId('context-card-pills'))
    .not.toBeInTheDocument();

const expectStatus = async (text: string, status: string) => {
  await expect
    .element(page.getByTestId('context-card-status'))
    .toHaveTextContent(text);
  await expect
    .element(page.getByTestId('context-card-status-dot'))
    .toHaveAttribute('data-status', status);
};

const expectNoStatus = () =>
  expect
    .element(page.getByTestId('context-card-status'))
    .not.toBeInTheDocument();

const expectViewMoreHref = (href: string) =>
  expect
    .element(page.getByRole('link', { name: 'View more' }))
    .toHaveAttribute('href', href);

describe('AI hover cards', () => {
  test('an LLM model pending review: amber, base model, version and the agents that use it', async () => {
    const requests = serve('/api/v1/llmModels/name/:fqn', {
      id: '7b2f0c2e-4b0e-4c55-9a51-1f0a8c2f0501',
      name: 'gpt_4o',
      displayName: 'GPT-4o',
      fullyQualifiedName: 'openai.gpt_4o',
      description: LONG_DESCRIPTION,
      governanceStatus: 'PendingReview',
      baseModel: 'gpt-4o',
      modelVersion: '2024-08-06',
      usedByAgents: [
        ref('aiApplication', 'support_bot'),
        ref('aiApplication', 'sql_helper'),
        ref('aiApplication', 'triage'),
      ],
    });
    await openCard(EntityType.LLM_MODEL, 'openai.gpt_4o');

    await expectTitle('GPT-4o');
    await expectStatus('Pending review', 'warning');
    await expectPills([
      'Base Model:gpt-4o',
      'Version:2024-08-06',
      'Used by:3 agents',
    ]);
    await expectViewMoreHref('/ai-registry/llmModel/openai.gpt_4o');

    expect(requests).toHaveLength(1);
    expect(requests[0].get('include')).toBe('all');
  });

  test('a sparse LLM model: no status and no pills', async () => {
    serve('/api/v1/llmModels/name/:fqn', {
      id: '7b2f0c2e-4b0e-4c55-9a51-1f0a8c2f0502',
      name: 'local_llama',
      fullyQualifiedName: 'ollama.local_llama',
    });
    await openCard(EntityType.LLM_MODEL, 'ollama.local_llama');

    await expectTitle('local_llama');
    await expectNoStatus();
    await expectNoPills();
  });

  test('an MCP server in production: green, its tools, resources and the apps that use it', async () => {
    const requests = serve('/api/v1/mcpServers/name/:fqn', {
      id: '7b2f0c2e-4b0e-4c55-9a51-1f0a8c2f0503',
      name: 'github_mcp',
      displayName: 'GitHub MCP',
      fullyQualifiedName: 'mcp.github_mcp',
      description: LONG_DESCRIPTION,
      developmentStage: 'Production',
      tools: [{ name: 'create_issue' }, { name: 'list_prs' }],
      resources: [{ name: 'repos' }],
      usedByApplications: [ref('aiApplication', 'support_bot')],
    });
    await openCard(EntityType.MCP_SERVER, 'mcp.github_mcp');

    await expectStatus('Production', 'success');
    await expectPills(['Tools:2', 'Resources:1', 'Used by:1 app']);
    await expectViewMoreHref('/ai-registry/mcpServer/mcp.github_mcp');

    expect(requests[0].get('fields')).toBe(
      'tools,resources,usedByApplications'
    );
    expect(requests[0].get('include')).toBe('all');
  });

  test('a sparse MCP server: no status and no pills', async () => {
    serve('/api/v1/mcpServers/name/:fqn', {
      id: '7b2f0c2e-4b0e-4c55-9a51-1f0a8c2f0504',
      name: 'scratch_mcp',
      fullyQualifiedName: 'mcp.scratch_mcp',
    });
    await openCard(EntityType.MCP_SERVER, 'mcp.scratch_mcp');

    await expectTitle('scratch_mcp');
    await expectNoStatus();
    await expectNoPills();
  });

  test('an AI application in staging: brand, its model, framework and tools', async () => {
    const requests = serve('/api/v1/aiApplications/name/:fqn', {
      id: '7b2f0c2e-4b0e-4c55-9a51-1f0a8c2f0505',
      name: 'support_bot',
      displayName: 'Support bot',
      fullyQualifiedName: 'agents.support_bot',
      description: LONG_DESCRIPTION,
      developmentStage: 'Staging',
      modelConfigurations: [
        { model: { ...ref('llmModel', 'gpt_4o'), displayName: 'GPT-4o' } },
      ],
      framework: { name: 'LangChain' },
      tools: [{ name: 'search' }, { name: 'sql' }, { name: 'email' }],
    });
    await openCard(EntityType.AI_APPLICATION, 'agents.support_bot');

    await expectStatus('Staging', 'brand');
    await expectPills(['Model:GPT-4o', 'Framework:LangChain', 'Tools:3']);
    await expectViewMoreHref('/ai-registry/aiApplication/agents.support_bot');

    expect(requests[0].get('include')).toBe('all');
  });

  test('a sparse AI application: no status and no pills', async () => {
    serve('/api/v1/aiApplications/name/:fqn', {
      id: '7b2f0c2e-4b0e-4c55-9a51-1f0a8c2f0506',
      name: 'prototype',
      fullyQualifiedName: 'agents.prototype',
    });
    await openCard(EntityType.AI_APPLICATION, 'agents.prototype');

    await expectTitle('prototype');
    await expectNoStatus();
    await expectNoPills();
  });

  test('a prompt template: its variables and the agents that use it', async () => {
    const requests = serve('/api/v1/promptTemplates/name/:fqn', {
      id: '7b2f0c2e-4b0e-4c55-9a51-1f0a8c2f0507',
      name: 'summarise_ticket',
      displayName: 'Summarise ticket',
      fullyQualifiedName: 'summarise_ticket',
      description: LONG_DESCRIPTION,
      variables: [{ name: 'ticket' }, { name: 'tone' }],
      usedByAgents: [
        ref('aiApplication', 'support_bot'),
        ref('aiApplication', 'triage'),
      ],
    });
    await openCard(EntityType.PROMPT_TEMPLATE, 'summarise_ticket');

    await expectTitle('Summarise ticket');
    await expectNoStatus();
    await expectPills(['Variables:2', 'Used by:2 agents']);
    await expectViewMoreHref('/ai-registry/promptTemplate/summarise_ticket');

    expect(requests[0].get('include')).toBe('all');
  });

  test('a sparse prompt template: no pills', async () => {
    serve('/api/v1/promptTemplates/name/:fqn', {
      id: '7b2f0c2e-4b0e-4c55-9a51-1f0a8c2f0508',
      name: 'draft',
      fullyQualifiedName: 'draft',
    });
    await openCard(EntityType.PROMPT_TEMPLATE, 'draft');

    await expectTitle('draft');
    await expectNoPills();
  });

  test('a pinned public memory: its title, how often it was used, when it was reviewed and its source', async () => {
    const requests = serve('/api/v1/contextCenter/memories/name/:fqn', {
      id: '7b2f0c2e-4b0e-4c55-9a51-1f0a8c2f0509',
      name: 'mem_8f2c',
      title: 'Revenue excludes refunds',
      fullyQualifiedName: 'mem_8f2c',
      description: LONG_DESCRIPTION,
      pinned: true,
      shareConfig: { visibility: 'Public' },
      usageCount: 12,
      lastReviewedAt: NOW - 3 * DAY_MS,
      sourceType: 'PageExtraction',
      sourceEntity: {
        ...ref('page', 'revenue_glossary'),
        displayName: 'Revenue glossary',
      },
    });
    await openCard(EntityType.CONTEXT_MEMORY, 'mem_8f2c');

    await expectTitle('Revenue excludes refunds');
    await expectStatus('Pinned · Public', 'gray');
    await expectPills(['Used:12 times', 'Reviewed']);

    await expect
      .element(page.getByTestId('context-card-row-source'))
      .toHaveTextContent('Revenue glossary');

    await expect
      .element(page.getByTestId('context-card-description'))
      .toBeVisible();
    await expect
      .element(page.getByTestId('context-card-view-more'))
      .not.toBeInTheDocument();

    expect(requests).toHaveLength(1);
    expect(requests[0].get('fields')).toBe('sourceEntity,sourceFile');
  });

  test('a sparse memory: its name, how it was made, no status and no pills', async () => {
    serve('/api/v1/contextCenter/memories/name/:fqn', {
      id: '7b2f0c2e-4b0e-4c55-9a51-1f0a8c2f0510',
      name: 'mem_0001',
      fullyQualifiedName: 'mem_0001',
      sourceType: 'Manual',
    });
    await openCard(EntityType.CONTEXT_MEMORY, 'mem_0001');

    await expectTitle('mem_0001');
    await expectNoStatus();
    await expectNoPills();

    await expect
      .element(page.getByTestId('context-card-row-source'))
      .toHaveTextContent('Manual');
  });
});
