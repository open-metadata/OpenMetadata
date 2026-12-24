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
 * A classification's page: the left list with each classification's term
 * count, the selected one's header, description and tags table, switching
 * and reloading, its owner, the Add/Edit Tag form for colon-separated names,
 * and each tag's usage count linking to its Assets tab. That the server
 * counts terms, inherits the owner onto tags, accepts colon names and
 * aggregates tag usage is ClassificationResourceIT's and TagResourceIT's job.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { ProviderType } from '../../../generated/entity/classification/classification';
import { AggregationRequest } from '../../../generated/search/aggregationRequest';
import {
  replaceEditorText,
  setUserOwners,
  USERS,
} from '../entity-matrix/entityMatrix';
import {
  PanelEntity,
  PANEL_ENTITIES,
  serveLineageTab,
} from '../explore-right-panel/exploreRightPanel.contract';
import { serveEntity } from '../fixtures/entityPage';
import { ADMIN } from '../fixtures/personas';
import { EMPTY_LIST, worker } from '../msw';
import { networkIdle } from '../network';
import { currentUrl, renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import {
  classificationOf,
  serveClassificationPage,
  serveTagPage,
  tagOf,
} from './tagPage';

const FIRST = classificationOf('PwFirstClassification', 10, { termCount: 1 });
const FIRST_TAG = tagOf(FIRST, 'PwFirstTag', 10);
const SECOND = classificationOf('PwSecondClassification', 11, {
  termCount: 7,
});
const SECOND_TAG = tagOf(SECOND, 'PwSecondTag', 11);
const NAME_VALIDATION_ERROR =
  'Name cannot contain double colons (::), greater-than (>), double quotes ("), or control characters.';

const serve = () =>
  serveClassificationPage(
    ADMIN,
    FIRST,
    [FIRST_TAG],
    [{ classification: SECOND, tags: [SECOND_TAG] }]
  );

const sidePanelItem = (classification: typeof FIRST) =>
  page
    .getByTestId('side-panel-classification')
    .filter({ hasText: classification.name });

const selected = () =>
  page.getByTestId('tags-left-panel').getByCSS('[aria-current="page"]');

const tagsTable = () => page.getByTestId('table');

/** Waits for the classification's own tag list, then for its rows. */
const expectClassificationShown = async (
  classification: typeof FIRST,
  tag: typeof FIRST_TAG,
  tagLists: URLSearchParams[]
) => {
  // A worker's first mount also loads the page's lazy route chunks.
  await expect
    .poll(() => tagLists.some((q) => q.get('parent') === classification.name), {
      timeout: scaled(60_000),
    })
    .toBe(true);

  await expect
    .element(selected(), { timeout: scaled(60_000) })
    .toHaveTextContent(classification.name);
  await expect.element(tagsTable().getByTestId(tag.name)).toBeInTheDocument();
  await expect.element(page.getByTestId('header')).toBeVisible();
  await expect
    .element(page.getByTestId('classification-owner-name'))
    .toBeVisible();
  await expect
    .element(page.getByTestId('description-container'))
    .toHaveTextContent(classification.description);
};

const openFirst = async () => {
  const served = serve();
  const screen = await renderApp(`/tags/${FIRST.name}`, ADMIN.user);
  await expectClassificationShown(FIRST, FIRST_TAG, served.tagLists);

  return { ...served, screen };
};

describe('Classification page', suiteTimeout(150_000), () => {
  test('Tags opens the first classification, with each one’s term count in the left list', async () => {
    const { tagLists } = serve();
    await renderApp('/tags', ADMIN.user);

    await expectClassificationShown(FIRST, FIRST_TAG, tagLists);

    await expect.poll(currentUrl).toBe(`/tags/${FIRST.name}`);
    await expect
      .element(sidePanelItem(FIRST).getByTestId('filter-count'))
      .toHaveTextContent(/^1$/);
    await expect
      .element(sidePanelItem(SECOND).getByTestId('filter-count'))
      .toHaveTextContent(/^7$/);
  });

  test('switching classifications shows the other’s tags, and a reload shows the same page', async () => {
    const { tagLists, screen } = await openFirst();

    await userEvent.click(sidePanelItem(SECOND));

    await expectClassificationShown(SECOND, SECOND_TAG, tagLists);

    await expect
      .poll(() => currentUrl().split('?')[0])
      .toBe(`/tags/${SECOND.name}`);

    expect(tagsTable().getByTestId(FIRST_TAG.name).query()).toBeNull();

    await networkIdle();
    await screen.unmount();
    const before = tagLists.length;
    await renderApp(`/tags/${SECOND.name}`, ADMIN.user);

    await expect.poll(() => tagLists.length).toBeGreaterThan(before);

    await expectClassificationShown(SECOND, SECOND_TAG, tagLists);

    await expect
      .element(sidePanelItem(FIRST).getByTestId('filter-count'))
      .toHaveTextContent(/^1$/);
  });

  test('an owner is added to and removed from the classification', async () => {
    const { server } = await openFirst();

    await setUserOwners([USERS[0]], false, 'add-owner');

    await expect
      .poll(() => (server.current().owners ?? []).map((o) => o.id))
      .toEqual([USERS[0].id]);
    await expect
      .element(
        page
          .getByTestId('classification-owner-name')
          .getByTestId(USERS[0].displayName)
      )
      .toBeVisible();

    await setUserOwners([], true, 'edit-owner');

    await expect.poll(() => server.current().owners ?? []).toEqual([]);
    await expect
      .element(
        page
          .getByTestId('classification-owner-name')
          .getByTestId(USERS[0].displayName)
      )
      .not.toBeInTheDocument();
  });

  test('the tag form rejects a double-colon name, creates and edits a colon-separated one, which then opens', async () => {
    const { creates, patches } = await openFirst();
    const colonName = 'ABC:DEF/SC:pw';
    const form = page.getByTestId('tags-form');
    const nameInput = form.getByTestId('name').getByRole('textbox');
    const description = () =>
      form.getByCSS('.om-block-editor[contenteditable="true"]');

    await userEvent.click(page.getByTestId('add-new-tag-button'));
    await userEvent.fill(nameInput, 'ABC::DEF');
    await userEvent.fill(description(), 'Colon tag');
    await userEvent.click(page.getByRole('button', { name: 'Save' }));

    await expect.element(form.getByText(NAME_VALIDATION_ERROR)).toBeVisible();

    expect(creates).toHaveLength(0);

    await userEvent.fill(nameInput, colonName);
    await userEvent.click(page.getByRole('button', { name: 'Save' }));

    await expect.poll(() => creates.map((c) => c.name)).toEqual([colonName]);
    await expect.element(form).not.toBeInTheDocument();

    const row = tagsTable()
      .getByRole('row')
      .filter({ has: page.getByTestId(colonName) });
    await userEvent.click(row.getByTestId('edit-button'));

    await expect.element(nameInput).toHaveValue(colonName);

    await replaceEditorText(description(), 'Edited colon tag');
    await userEvent.click(page.getByRole('button', { name: 'Save' }));

    await expect.poll(() => patches).toHaveLength(1);
    await expect.element(row).toHaveTextContent('Edited colon tag');

    // The fake classification server stores a created tag as its 90th.
    const created = tagOf(FIRST, colonName, 90, {
      description: 'Edited colon tag',
    });
    serveTagPage(created, FIRST, ADMIN);
    await networkIdle();
    await userEvent.click(tagsTable().getByTestId(colonName));

    await expect
      .element(page.getByTestId('entity-header-name'), {
        timeout: scaled(30_000),
      })
      .toHaveTextContent(colonName);
    await expect
      .element(page.getByTestId('viewer-container'))
      .toHaveTextContent('Edited colon tag');
  });

  test('the version history shows a version’s description and the disabled state after each toggle', async () => {
    // Only a system classification offers Disable in its manage menu.
    const previous = classificationOf('PwVersioned', 14, {
      version: 0.1,
      provider: ProviderType.System,
      disabled: false,
    });
    const versioned = {
      ...previous,
      version: 0.2,
      description: 'Description for newly added service',
      changeDescription: {
        fieldsAdded: [
          {
            name: 'description',
            newValue: 'Description for newly added service',
          },
        ],
        fieldsUpdated: [],
        fieldsDeleted: [],
        previousVersion: 0.1,
      },
    };
    const { server, tagLists } = serveClassificationPage(ADMIN, versioned, [
      tagOf(versioned, 'PwVersionedTag', 14),
    ]);
    // The latest version is whatever the classification is now.
    worker.use(
      http.get('/api/v1/classifications/:id/versions', () =>
        HttpResponse.json({
          entityType: 'classification',
          versions: [server.current(), previous].map((v) => JSON.stringify(v)),
        })
      ),
      http.get('/api/v1/classifications/:id/versions/:version', ({ params }) =>
        HttpResponse.json(
          params.version === '0.1' ? previous : server.current()
        )
      )
    );
    await renderApp(`/tags/${versioned.name}`, ADMIN.user);
    await expectClassificationShown(
      versioned,
      tagOf(versioned, 'PwVersionedTag', 14),
      tagLists
    );
    const versionData = page.getByTestId('version-data');
    const openVersion = async () => {
      await userEvent.click(page.getByTestId('version-button'));

      await expect
        .poll(currentUrl)
        .toBe(`/tags/${versioned.name}/versions/0.2`);
      await expect
        .element(versionData.getByText('Description for newly added service'))
        .toBeVisible();
    };
    const toggleFromDetails = async (disabled: boolean) => {
      await userEvent.click(page.getByTestId('version-button'));

      await expect.poll(currentUrl).toBe(`/tags/${versioned.name}`);

      await userEvent.click(page.getByTestId('manage-button'));
      await userEvent.click(page.getByTestId('enable-disable'));

      await expect.poll(() => server.current().disabled).toBe(disabled);
    };

    await openVersion();
    await toggleFromDetails(true);
    await openVersion();

    await expect.element(versionData.getByTestId('disabled')).toBeVisible();

    await toggleFromDetails(false);
    await openVersion();
    await networkIdle();

    expect(versionData.getByTestId('disabled').query()).toBeNull();
    expect(server.patches).toEqual([
      [{ op: 'replace', path: '/disabled', value: true }],
      [{ op: 'replace', path: '/disabled', value: false }],
    ]);
  });

  describe('usage counts', () => {
    const USED = tagOf(FIRST, 'PwUsedTag', 12);
    const UNUSED = tagOf(FIRST, 'PwUnusedTag', 13);
    const TABLE_CONFIG = PANEL_ENTITIES.Table;
    const TABLE = TABLE_CONFIG.make() as PanelEntity;
    const TABLE_HIT = { ...TABLE, entityType: 'table' };

    /** The `all` index's terms aggregation over the tags asked for. */
    const openUsage = async () => {
      const aggregations: AggregationRequest[] = [];
      worker.use(
        http.post('/api/v1/search/aggregate', async ({ request }) => {
          const body = (await request.json()) as AggregationRequest;
          aggregations.push(body);

          return HttpResponse.json({
            hits: { total: { value: 2 }, hits: [] },
            aggregations: {
              [`sterms#${body.fieldName}`]: {
                buckets: [
                  {
                    key: USED.fullyQualifiedName?.toLowerCase(),
                    doc_count: 2,
                  },
                ],
              },
            },
          });
        })
      );
      serveClassificationPage(ADMIN, FIRST, [USED, UNUSED]);
      await renderApp(`/tags/${FIRST.name}`, ADMIN.user);

      await expect
        .element(page.getByTestId(`usage-count-${USED.name}`), {
          timeout: scaled(60_000),
        })
        .toHaveTextContent(/^2$/);

      return aggregations;
    };

    test('shows how many assets carry each tag, linking only a used one', async () => {
      const aggregations = await openUsage();

      await expect
        .element(page.getByTestId(`usage-count-${UNUSED.name}`))
        .toHaveTextContent(/^0$/);

      expect(
        page.getByTestId(`usage-count-${UNUSED.name}`).element().tagName
      ).not.toBe('A');
      expect(aggregations[0]).toEqual(
        expect.objectContaining({ index: 'all', fieldName: 'tags.tagFQN' })
      );
      expect(aggregations[0].fieldValue).toBe(
        '(pwfirstclassification\\.pwusedtag|pwfirstclassification\\.pwunusedtag)'
      );
    });

    test('the usage count opens the tag’s assets', async () => {
      await openUsage();
      serveTagPage(USED, FIRST, ADMIN, [TABLE_HIT]);
      // The Assets tab previews its first hit on load (AssetsTabs selects
      // `hits[0]`), so the summary panel fetches the table behind the card.
      serveEntity<PanelEntity>(TABLE_CONFIG.endpoint, TABLE);
      TABLE_CONFIG.serveSchema?.();
      serveLineageTab(TABLE_HIT);
      worker.use(
        http.get('/api/v1/dataQuality/testCases/testCaseIncidentStatus', () =>
          HttpResponse.json(EMPTY_LIST)
        )
      );
      await networkIdle();

      await userEvent.click(page.getByTestId(`usage-count-${USED.name}`));

      await expect
        .poll(currentUrl)
        .toBe(`/tag/${USED.fullyQualifiedName}/assets`);
      await expect
        .element(
          page.getByTestId(`table-data-card_${TABLE.fullyQualifiedName}`),
          { timeout: scaled(30_000) }
        )
        .toBeVisible();

      await networkIdle();
    });
  });
});
