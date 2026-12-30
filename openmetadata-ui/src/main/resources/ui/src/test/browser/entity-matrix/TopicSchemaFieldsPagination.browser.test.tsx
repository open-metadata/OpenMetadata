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
 * The Topic schema fields tests of playwright/e2e/Features/Pagination.spec.ts
 * and Features/Topic.spec.ts: the topic page pages its 60 schema fields from
 * the server 15 at a time, counts them on the Schema tab, keeps the page (and
 * a search) in the URL across a reload, changes the page size, and keeps an
 * edit made on a later page. The server's paging is ChildFieldPaginationIT's.
 */
import { http } from 'msw';
import { describe, expect, test } from 'vitest';
import { cleanup } from 'vitest-browser-react';
import { page, userEvent } from 'vitest/browser';
import { DataTypeTopic, Topic } from '../../../generated/entity/data/topic';
import { makeTopic } from '../fixtures/dataAssets';
import { ADMIN } from '../fixtures/personas';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { currentUrl, renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import { entityConfig, mountEntityPage, saveDescription } from './entityMatrix';

const base = makeTopic();
const TOPIC_FQN = base.fullyQualifiedName ?? '';
const fieldName = (i: number) => `pw_test_field_${i}`;
const FIELDS = Array.from({ length: 60 }, (_, i) => ({
  name: fieldName(i + 1),
  fullyQualifiedName: `${TOPIC_FQN}.${fieldName(i + 1)}`,
  dataType: DataTypeTopic.String,
  description: `Test field ${i + 1} for pagination testing`,
  tags: [],
}));
const TOPIC: Topic = { ...base, messageSchema: { schemaFields: FIELDS } };

const table = () => page.getByTestId('topic-schema-fields-table');
const field = (i: number) => table().getByText(fieldName(i), { exact: true });
const indicator = () => page.getByTestId('page-indicator');
const rows = () =>
  table().getByCSS('tbody > tr[data-row-key]').elements().length;

/**
 * Opens the topic page at `?pageSize=15` and records every request for its
 * fields, list or search (`/columns/search`), which the column store answers.
 */
const open = async () => {
  await mountEntityPage(
    {
      ...entityConfig('Topic'),
      url: `/topic/${encodeURIComponent(TOPIC_FQN)}?pageSize=15`,
      make: () => TOPIC,
    },
    ADMIN
  );
  const requests: URL[] = [];
  worker.use(
    http.get('/api/v1/topics/name/:fqn/columns*', ({ request }) => {
      requests.push(new URL(request.url));
    })
  );

  await expect.element(field(1), { timeout: scaled(30_000) }).toBeVisible();

  await networkIdle();

  return requests;
};

const last = (requests: URL[]) => {
  expect(requests.length, 'field requests').toBeGreaterThan(0);

  return requests[requests.length - 1];
};

/** Unmounts and mounts the app at the URL the page is on, as a reload does. */
const reload = async () => {
  const url = currentUrl();
  await cleanup();
  await renderApp(url);
};

describe('Topic schema fields pagination', suiteTimeout(90_000), () => {
  test('Next pages from the server, survives a reload, and the page size changes the limit', async () => {
    const requests = await open();

    await expect.element(page.getByTestId('previous')).toBeDisabled();
    expect(rows()).toBe(15);

    await userEvent.click(page.getByTestId('next'));

    await expect.element(field(16)).toBeVisible();
    await expect.element(field(1)).not.toBeInTheDocument();
    expect(last(requests).searchParams.get('offset')).toBe('15');
    expect(last(requests).searchParams.get('limit')).toBe('15');
    await expect.element(page.getByTestId('previous')).toBeEnabled();
    await expect.poll(currentUrl).toContain('currentPage=2');

    await networkIdle();
    await reload();

    await expect.element(field(16), { timeout: scaled(30_000) }).toBeVisible();
    await expect.element(indicator()).toHaveTextContent(/2\s*of\s*4/);
    expect(last(requests).searchParams.get('offset')).toBe('15');

    const dropdown = page.getByTestId('page-size-selection-dropdown');

    await expect.element(dropdown).toHaveTextContent('15 / Page');

    await userEvent.click(dropdown);
    await userEvent.click(page.getByRole('menuitem', { name: '25 / Page' }));

    await expect
      .poll(() => last(requests).searchParams.get('limit'))
      .toBe('25');
    await expect.element(dropdown).toHaveTextContent('25 / Page');
    await expect.poll(rows).toBe(25);
  });

  test('a search restarts at page 1, pages its hits and survives a reload', async () => {
    const requests = await open();

    await userEvent.click(page.getByTestId('next'));

    await expect.element(indicator()).toHaveTextContent(/2\s*of\s*4/);

    await userEvent.fill(page.getByTestId('searchbar'), 'pw');

    await expect
      .poll(() => last(requests).pathname)
      .toMatch(/\/columns\/search$/);
    expect(last(requests).searchParams.get('q')).toBe('pw');
    expect(last(requests).searchParams.get('offset')).toBe('0');
    await expect.poll(currentUrl).toContain('columnSearch=pw');
    await expect.element(indicator()).toHaveTextContent(/1\s*of\s*4/);
    await expect.element(page.getByTestId('previous')).toBeDisabled();

    await userEvent.click(page.getByTestId('next'));

    await expect
      .poll(() => last(requests).searchParams.get('offset'))
      .toBe('15');
    expect(last(requests).pathname).toMatch(/\/columns\/search$/);
    await expect.element(indicator()).toHaveTextContent(/2\s*of\s*4/);
    await expect.element(page.getByTestId('previous')).toBeEnabled();

    await networkIdle();
    const before = requests.length;
    await reload();

    await expect.poll(() => requests.length).toBeGreaterThan(before);
    expect(last(requests).pathname).toMatch(/\/columns\/search$/);
    expect(last(requests).searchParams.get('offset')).toBe('15');
    await expect.element(page.getByTestId('searchbar')).toHaveValue('pw');
    await expect.element(indicator()).toHaveTextContent(/2\s*of\s*4/);
    await expect.element(field(16)).toBeVisible();
  });

  test('the Schema tab counts every field, not one page of them', async () => {
    await open();

    await expect
      .element(page.getByRole('tab', { name: /Schema/ }))
      .toHaveTextContent('60');
  });

  test('a field edited on page 2 keeps its description after a reload', async () => {
    const requests = await open();
    const row = () =>
      table().getByCSS(`[data-row-key="${TOPIC_FQN}.${fieldName(17)}"]`);
    await userEvent.click(page.getByTestId('next'));

    await expect.element(field(17)).toBeVisible();

    await saveDescription(
      row().getByTestId('description').first().getByTestId('edit-button'),
      'Paged field description'
    );

    await expect.element(row()).toHaveTextContent('Paged field description');

    await networkIdle();
    await reload();

    await expect
      .element(row(), { timeout: scaled(30_000) })
      .toHaveTextContent('Paged field description');
    expect(last(requests).searchParams.get('offset')).toBe('15');
  });
});
