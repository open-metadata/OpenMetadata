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
 * The Context Center's AI Context persona table (open a persona, toggle its
 * context, page through) and what a non-admin may do there and on a persona's
 * page. Who the server lets read or write is PersonaAIContextIT's job.
 */
import { describe, expect, test } from 'vitest';
import { cleanup } from 'vitest-browser-react';
import { page, userEvent } from 'vitest/browser';
import { Persona } from '../../../generated/entity/teams/persona';
import { User } from '../../../generated/entity/teams/user';
import { uid } from '../fixtures/entities';
import { DATA_CONSUMER, servePersona } from '../fixtures/personas';
import { networkIdle } from '../network';
import { currentUrl } from '../renderWithApp';
import { closeToastsAfterEach, renderWithToasts } from '../session';
import { scaled, suiteTimeout } from '../timeouts';
import {
  NEXT_PAGE_CURSOR,
  openPersonaContext,
  PERSONA,
  PROBE_RULE,
  servePersonaContext,
  servePersonaList,
  writesTo,
} from './personaAIContext';

closeToastsAfterEach();

const LIST_URL = '/context-center/ai-context';

const listed: Persona = {
  ...PERSONA,
  userCount: 2,
  contextDefinition: {
    cacheTtlMinutes: 30,
    characterBudget: 400000,
    enabled: true,
    rules: [PROBE_RULE],
  },
};
const secondPage: Persona = {
  ...listed,
  id: uid('5a1c0e00', 2),
  name: 'pw_second_page_persona',
  fullyQualifiedName: 'pw_second_page_persona',
  displayName: 'PW Second Page Persona',
};

const row = (persona: Persona) =>
  page.getByTestId(`ai-context-persona-${persona.name}`);

const openList = async (user?: User) => {
  await renderWithToasts(LIST_URL, user);

  await expect
    .element(row(listed).or(row(secondPage)), { timeout: scaled(60_000) })
    .toBeVisible();
};

describe('Persona AI context list', suiteTimeout(300_000), () => {
  test("clicking a row opens that persona's AI context", async () => {
    servePersonaList([[listed]]);
    servePersonaContext([PROBE_RULE]);
    await openList();
    await userEvent.click(row(listed).getByTestId('ai-context-persona-rules'));

    await expect
      .element(page.getByTestId('persona-ai-context'), {
        timeout: scaled(60_000),
      })
      .toBeVisible();
    await expect
      .element(page.getByTestId('context-rule-card'))
      .toHaveTextContent(PROBE_RULE.name);

    expect(currentUrl()).toBe(`${LIST_URL}/${PERSONA.fullyQualifiedName}`);
  });

  test('toggling Enabled saves it without opening the persona', async () => {
    servePersonaList([[listed]]);
    const server = servePersonaContext([PROBE_RULE]);
    await openList();
    const toggle = row(listed).getByRole('switch');

    await expect.element(toggle).toBeChecked();

    await userEvent.click(
      page.getByTestId(`ai-context-persona-enabled-${listed.name}`)
    );

    await expect.poll(() => writesTo(server, 'PUT').length).toBe(1);

    expect(writesTo(server, 'PUT')[0].body).toEqual({
      cacheTtlMinutes: 30,
      characterBudget: 400000,
      enabled: false,
    });

    await expect.element(toggle).not.toBeChecked();
    await expect
      .element(page.getByTestId('context-center-ai-context-page'))
      .toBeVisible();
  });

  test('a non-admin cannot toggle context and never requests cache status', async () => {
    servePersona(DATA_CONSUMER);
    const server = servePersonaList([[listed]]);
    await openList(DATA_CONSUMER.user);
    await networkIdle();

    expect(server.personaReads).toHaveLength(1);

    await expect.element(row(listed).getByRole('switch')).toBeDisabled();

    expect(server.statusReads).toHaveLength(0);
  });

  test('next page fetches personas and their status with the same cursor, and a reload stays there', async () => {
    const server = servePersonaList([[listed], [secondPage]], 30);
    await openList();
    await userEvent.click(page.getByTestId('next'));

    await expect.element(row(secondPage)).toBeVisible();
    await expect.element(row(listed)).not.toBeInTheDocument();

    expect(server.personaReads.at(-1)?.get('after')).toBe(NEXT_PAGE_CURSOR);
    expect(server.statusReads.at(-1)?.get('after')).toBe(NEXT_PAGE_CURSOR);

    const reloadedAt = server.personaReads.length;
    const url = currentUrl();
    await cleanup();
    await renderWithToasts(url);

    await expect
      .element(row(secondPage), { timeout: scaled(60_000) })
      .toBeVisible();

    expect(server.personaReads[reloadedAt].get('after')).toBe(NEXT_PAGE_CURSOR);
  });
});

describe('Persona AI context access', suiteTimeout(300_000), () => {
  test('a read-only user sees the rules and no way to change them', async () => {
    servePersona(DATA_CONSUMER);
    const server = servePersonaContext([PROBE_RULE]);
    await openPersonaContext(DATA_CONSUMER.user);

    await expect
      .element(page.getByTestId('context-rule-card'))
      .toHaveTextContent(PROBE_RULE.name);
    await expect
      .element(page.getByTestId('persona-ai-context-settings-card'))
      .toHaveAttribute('data-disabled', 'true');

    for (const testId of [
      'add-context-rule',
      'empty-add-context-rule',
      'edit-context-rule',
      'delete-context-rule',
      'preview-persona-context',
    ]) {
      expect(page.getByTestId(testId).elements()).toHaveLength(0);
    }

    expect(server.documentReads()).toBe(0);
  });

  test('an admin reaches the same page with the edit affordances', async () => {
    servePersonaContext([PROBE_RULE]);
    await openPersonaContext();

    await expect
      .element(page.getByTestId('context-rule-card'))
      .toHaveTextContent(PROBE_RULE.name);
    await expect.element(page.getByTestId('add-context-rule')).toBeVisible();
    await expect.element(page.getByTestId('edit-context-rule')).toBeVisible();
    await expect
      .element(page.getByTestId('preview-persona-context'))
      .toBeVisible();
    await expect
      .element(page.getByTestId('persona-ai-context-settings-card'))
      .toHaveAttribute('data-disabled', 'false');
  });
});
