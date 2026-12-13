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
 * The approval task of a glossary term, opened in AI mode from the term's
 * Activity Feeds & Tasks › Tasks (the same task panel as Inbox › Triage): an
 * agent's proposal shows the agent's confidence and reasons, so an approver
 * deciding there sees the evidence the term's banner holds; a person's
 * proposal asks for none. Classic mode keeps the legacy task panel.
 */
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { DefaultAppMode } from '../../../generated/api/configuration/appConfiguration';
import { MemoryDerivation } from '../../../generated/entity/context/memoryDerivation';
import {
  EntityStatus,
  GlossaryTerm,
  ProviderType,
} from '../../../generated/entity/data/glossaryTerm';
import { TaskCategory, TaskType } from '../../../generated/entity/tasks/task';
import { queryClient } from '../../../queryClient';
import { mountApp, serveShellChrome } from '../app-mode/appMode';
import { servePickers } from '../entity-matrix/entityMatrix';
import { uid } from '../fixtures/entities';
import { serveEntity } from '../fixtures/entityPage';
import { ADMIN } from '../fixtures/personas';
import { glossaryOf, serveGlossaryPage } from '../glossary/glossaryPage';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { scaled, suiteTimeout } from '../timeouts';
import { serveTasks, taskOf, userRef } from './taskServer';

const GLOSSARY = glossaryOf('PW_Evidence_Glossary', 121);
const TERM_NAME = 'PW_Evidence_Term';
const TERM_FQN = `${GLOSSARY.fullyQualifiedName}.${TERM_NAME}`;
const REASON = 'The memory defines a durable regulatory framework.';

const termOf = (provider: ProviderType): GlossaryTerm => ({
  id: uid('7c2e3fc1', 1),
  name: TERM_NAME,
  displayName: TERM_NAME,
  fullyQualifiedName: TERM_FQN,
  description: `Term ${TERM_NAME}`,
  entityStatus: EntityStatus.InReview,
  provider,
  glossary: {
    id: GLOSSARY.id,
    type: 'glossary',
    name: GLOSSARY.name,
    fullyQualifiedName: GLOSSARY.fullyQualifiedName,
  },
});

const approvalOf = (term: GlossaryTerm, provider: ProviderType) =>
  taskOf(
    1,
    {
      id: term.id,
      type: 'glossaryTerm',
      name: term.name,
      fullyQualifiedName: term.fullyQualifiedName,
    },
    {
      category: TaskCategory.Approval,
      type: TaskType.RequestApproval,
      assignees: [userRef(ADMIN.user)],
      payload: { proposal: { provider, agent: 'Glossary Agent' } },
    }
  );

/** The term's page with `provider`'s proposal under review; returns the derivation reads. */
const openTermTask = async (provider: ProviderType) => {
  queryClient.clear();
  const term = termOf(provider);
  const task = approvalOf(term, provider);
  const derivationReads: URLSearchParams[] = [];
  const derivation: MemoryDerivation = {
    entity: { id: term.id, type: 'glossaryTerm' },
    memory: { id: uid('7c2e3fc2', 1), type: 'contextMemory', name: 'popia' },
    evidence: { agent: 'Glossary Agent', confidence: 0.88, reasons: [REASON] },
  };

  servePickers();
  serveGlossaryPage([{ glossary: GLOSSARY, terms: [{ name: TERM_NAME }] }]);
  serveEntity('glossaryTerms', term);
  serveTasks([task], userRef(ADMIN.user));
  worker.use(
    http.get('/api/v1/system/settings/glossarySettings', () =>
      HttpResponse.json({ config_type: 'glossarySettings', config_value: {} })
    ),
    // The panel's downstream-assets count: none downstream.
    http.get('/api/v1/lineage/getLineageByEntityCount', () =>
      HttpResponse.json({
        nodes: {},
        upstreamEdges: {},
        downstreamEdges: {},
        paginationInfo: { totalDownstreamEntities: 0 },
      })
    ),
    http.get('/api/v1/contextCenter/memories/derivations', ({ request }) => {
      derivationReads.push(new URL(request.url).searchParams);

      return HttpResponse.json({
        data: [derivation],
        paging: { total: 1 },
      });
    })
  );

  await mountApp(`/glossary/${TERM_FQN}`, DefaultAppMode.AI);

  await expect
    .element(page.getByTestId('entity-header-display-name'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();

  await userEvent.click(page.getByRole('tab', { name: /Activity Feeds/i }));
  await userEvent.click(page.getByRole('tab', { name: /^Tasks/ }));
  const row = page.getByTestId(`inbox-task-${task.id}`);

  await expect.element(row, { timeout: scaled(30_000) }).toBeVisible();

  await userEvent.click(row);

  await expect.element(page.getByTestId('task-byline')).toBeVisible();

  await networkIdle();

  return { derivationReads, term };
};

// The term's banner sits on Overview, so the only evidence on this tab is the task panel's.
const panelEvidence = () => page.getByTestId('proposal-evidence');

beforeEach(serveShellChrome);

describe('A glossary term’s approval task', suiteTimeout(200_000), () => {
  test('an agent’s proposal shows the agent’s confidence and reasons in the task panel', async () => {
    const { derivationReads, term } = await openTermTask(
      ProviderType.Automation
    );

    await expect.element(panelEvidence()).toBeVisible();
    await expect.element(panelEvidence()).toHaveTextContent(REASON);
    await expect.element(panelEvidence()).toHaveTextContent('88%');

    expect(
      derivationReads.some((params) =>
        params.get('entityIds')?.split(',').includes(term.id)
      )
    ).toBe(true);
  });

  test('a person’s proposal asks for no evidence and shows none', async () => {
    const { derivationReads } = await openTermTask(ProviderType.User);

    await expect.element(panelEvidence()).not.toBeInTheDocument();

    expect(derivationReads).toHaveLength(0);
  });
});
