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
 * The Learning Resources settings page
 * (playwright/e2e/Pages/LearningResources.spec.ts): the add form, the
 * preview player, the views, and the search and filters the list sends. That
 * the server stores and filters resources is LearningResourceIT's job.
 */
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  ResourceCategory,
  ResourceType,
  Status,
} from '../../../generated/entity/learning/learningResource';
import { networkIdle } from '../network';
import { closeToastsAfterEach, renderWithToasts } from '../session';
import { chooseOption, fillField } from '../settings/platformSettings';
import { scaled, suiteTimeout } from '../timeouts';
import {
  learningResource,
  LearningServer,
  serveLearningResources,
} from './learningResources';

const ROUTE = '/settings/preferences/learning-resources';

const VIDEO = learningResource('PW_Video_Resource', {
  resourceType: ResourceType.Video,
  categories: [ResourceCategory.Discovery],
  contexts: [{ pageId: 'glossary' }],
  status: Status.Active,
});
const STORYLANE = learningResource('PW_Storylane_Resource', {
  resourceType: ResourceType.Storylane,
  categories: [ResourceCategory.DataGovernance],
  contexts: [{ pageId: 'lineage' }],
  status: Status.Draft,
  source: { url: 'https://app.storylane.io/share/pw-tour' },
});

const drawer = () => page.getByTestId('learning-resource-form-drawer');
const rowsShown = () => page.getByTestId('learning-resources-table-body');

const open = async (): Promise<LearningServer> => {
  const server = serveLearningResources([VIDEO, STORYLANE]);
  await renderWithToasts(ROUTE);

  await expect
    .element(page.getByText(VIDEO.displayName ?? ''), {
      timeout: scaled(60_000),
    })
    .toBeVisible();

  await networkIdle();

  return server;
};

const openForm = async () => {
  await userEvent.click(page.getByTestId('create-resource'));

  await expect.element(drawer()).toBeVisible();
  // A press while the drawer slides in lands on a moving field and is dropped.
  await expect
    .poll(() => document.querySelectorAll('[data-entering]').length)
    .toBe(0);
};

/** Picks `option` in a multi-select; its list stays open after a pick. */
const chooseMany = async (testId: string, option: string) => {
  await userEvent.click(drawer().getByTestId(testId).getByRole('combobox'));
  await userEvent.click(
    page.getByRole('option', { name: option, exact: true })
  );
  await userEvent.keyboard('{Escape}');

  await expect.element(drawer().getByTestId(testId)).toHaveTextContent(option);
};

const fillForm = async (
  name: string,
  type: string,
  context: string,
  url: string
) => {
  await fillField('name-input', name);
  await userEvent.fill(
    drawer().getByTestId('description-input').getByRole('textbox'),
    `${name} description`
  );
  await chooseOption('resource-type-select', type);
  await chooseMany('categories-select', 'Discovery');
  await chooseMany('contexts-select', context);
  await fillField('source-url-input', url);
  await chooseOption('status-select', 'Active');
};

const save = async (server: LearningServer) => {
  await userEvent.click(page.getByTestId('save-resource'));

  await expect.poll(() => server.creates.length).toBe(1);
  await expect.element(drawer()).not.toBeInTheDocument();
};

/** The filter params of the last list request. */
const lastList = (server: LearningServer) =>
  Object.fromEntries(server.lists.at(-1) ?? []);

const applyFilter = async (label: string, option: string) => {
  await userEvent.click(page.getByTestId(`search-dropdown-${label}`));

  await expect.element(page.getByTestId('drop-down-menu')).toBeVisible();

  await userEvent.click(page.getByTestId(option));
  await userEvent.click(page.getByTestId('update-btn'));

  await expect
    .element(page.getByTestId('drop-down-menu'))
    .not.toBeInTheDocument();
};

closeToastsAfterEach();

describe('Learning Resources page', suiteTimeout(180_000), () => {
  test('saving an empty form names the required field and sends nothing', async () => {
    const server = await open();
    await openForm();
    await userEvent.click(page.getByTestId('save-resource'));

    await expect
      .element(
        drawer()
          .getByText(/name.*required/i)
          .first()
      )
      .toBeVisible();

    await userEvent.click(page.getByTestId('cancel-resource'));

    await expect.element(drawer()).not.toBeInTheDocument();

    expect(server.creates).toEqual([]);
  });

  test.each([
    ['Video', 'Glossary', 'glossary', 'https://www.youtube.com/watch?v=pw'],
    ['Link', 'Domain', 'domain', 'https://docs.example.com/guide'],
  ])(
    'a %s resource is created with what was entered',
    async (type, context, pageId, url) => {
      const server = await open();
      await openForm();
      await fillForm(`PW_Create_${type}`, type, context, url);
      await save(server);

      expect(server.creates[0]).toEqual(
        expect.objectContaining({
          name: `PW_Create_${type}`,
          description: `PW_Create_${type} description`,
          resourceType: type,
          categories: ['Discovery'],
          contexts: [{ pageId }],
          source: expect.objectContaining({ url }),
          status: 'Active',
        })
      );
    }
  );

  test('clicking a row previews the resource in the player', async () => {
    await open();
    await userEvent.click(page.getByText(VIDEO.displayName ?? ''));
    const player = page.getByTestId('resource-player-dialog');

    await expect.element(player).toBeVisible();
    await expect
      .element(player.getByText(VIDEO.displayName ?? '').first())
      .toBeVisible();

    await userEvent.click(page.getByTestId('close-resource-player'));

    await expect.element(player).not.toBeInTheDocument();
  });

  test('the card view and the table view switch', async () => {
    await open();

    await expect.element(rowsShown()).toBeVisible();

    await userEvent.click(page.getByTestId('card-view-toggle'));

    await expect.element(rowsShown()).not.toBeInTheDocument();

    await userEvent.click(page.getByTestId('table-view-toggle'));

    await expect.element(rowsShown()).toBeVisible();
  });

  test('a search is sent and lists only the matching resource', async () => {
    const server = await open();
    await userEvent.fill(
      page.getByRole('textbox', { name: 'Search Resource' }),
      VIDEO.name
    );

    await expect.poll(() => lastList(server).search).toBe(VIDEO.name);
    await expect
      .element(page.getByText(STORYLANE.displayName ?? ''))
      .not.toBeInTheDocument();
    await expect.element(page.getByText(VIDEO.displayName ?? '')).toBeVisible();
  });

  test.each([
    ['Type', 'Video', 'resourceType', 'Video', 'type'],
    ['Categories', 'Discovery', 'category', 'Discovery', 'category'],
    ['Context', 'glossary', 'pageId', 'Glossary', 'context'],
    ['Status', 'Active', 'status', 'Active', 'status'],
  ])(
    'the %s filter sends %s and shows its chip',
    async (label, option, param, chip, chipId) => {
      const server = await open();
      await applyFilter(label, option);

      await expect.poll(() => lastList(server)[param]).toBe(option);
      await expect
        .element(page.getByTestId(`filter-chip-${chipId}`).getByTitle(chip))
        .toBeVisible();
      await expect
        .element(page.getByText(STORYLANE.displayName ?? ''))
        .not.toBeInTheDocument();
    }
  );

  test('Clear All drops every filter from the next request', async () => {
    const server = await open();
    await applyFilter('Type', 'Video');

    await expect.poll(() => lastList(server).resourceType).toBe('Video');

    await userEvent.click(page.getByRole('button', { name: /clear all/i }));

    await expect
      .element(page.getByTestId('filter-chip-type'))
      .not.toBeInTheDocument();
    await expect.poll(() => lastList(server).resourceType).toBeUndefined();

    expect(lastList(server)).not.toHaveProperty('search');
    await expect
      .element(page.getByText(STORYLANE.displayName ?? ''))
      .toBeVisible();
  });
});
