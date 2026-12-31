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
 * Blocks that show something from the catalog: choosing it, and what is left of the block when it
 * is deleted or not for everyone. The whole signed-in app is real; only the network is mocked.
 */
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { ReplacementType } from '../../../../generated/entity/feed/inlineReview';
import {
  articleBody,
  AUTOSAVE_WAIT,
  openArticle,
  pickMode,
  typeInArticle,
} from '../../../../test/browser/app-mode/articlePage';
import { makeSuggestion } from '../../../../test/browser/fixtures/inlineReviews';
import { makeArticle } from '../../../../test/browser/fixtures/knowledgePages';
import {
  ADMIN,
  DENIED_EVERY_OPERATION,
} from '../../../../test/browser/fixtures/personas';
import { worker } from '../../../../test/browser/msw';
import { suiteTimeout } from '../../../../test/browser/timeouts';

const PAGE_SIZE = 20;
const id = (last: number) =>
  `b2f7c1de-0000-4000-8000-${String(last).padStart(12, '0')}`;
const CREDIT_RISK = { id: id(900), type: 'team', name: 'Credit Risk' };

/** What the catalog holds, as the API and the search return it. */
const TABLE = {
  id: id(1),
  entityType: 'table',
  path: 'tables',
  name: 'consumers',
  fullyQualifiedName: 'Snowflake.raw.bureau.consumers',
  description: 'One row per consumer.',
  owners: [CREDIT_RISK],
  testSuite: { id: id(901), type: 'testSuite' },
};
const DASHBOARD = {
  id: id(2),
  entityType: 'dashboard',
  path: 'dashboards',
  name: 'risk_overview',
  fullyQualifiedName: 'Tableau.risk_overview',
};
const AI_APPLICATION = {
  id: id(3),
  entityType: 'aiApplication',
  path: 'aiApplications',
  name: 'CreditAssistant',
  fullyQualifiedName: 'CreditAssistant',
  description: 'Answers questions about credit.',
};
const METRIC = {
  id: id(4),
  entityType: 'metric',
  path: 'metrics',
  name: 'late_rate',
  fullyQualifiedName: 'late_rate',
};
type Item = Omit<typeof AI_APPLICATION, 'description'> & {
  description?: string;
  deleted?: boolean;
};
const CATALOG: Item[] = [TABLE, DASHBOARD, AI_APPLICATION, METRIC];

const readFilter = (request: Request): string[][] => {
  const { query } = JSON.parse(
    new URL(request.url).searchParams.get('query_filter') ?? '{}'
  );

  return ['entityType', 'id.keyword'].map(
    (field) =>
      query.bool.filter.find(({ terms }: { terms: object }) => field in terms)
        ?.terms[field]
  );
};

/** Answers for the catalog the way the server does: by words, type and id, a page at a time. */
const serveCatalog = (items: Item[]) => {
  const searches: string[] = [];
  const matching = (request: Request) => {
    const { searchParams } = new URL(request.url);
    const words = (searchParams.get('q') ?? '').replaceAll(/[*\\]/g, '');
    const isMetric = (searchParams.get('index') ?? '').startsWith('metric');

    return items.filter(
      ({ name, entityType }) =>
        name.toLowerCase().includes(words.toLowerCase()) &&
        (entityType === 'metric') === isMetric
    );
  };
  worker.use(
    http.get('/api/v1/search/query', ({ request }) => {
      const { searchParams } = new URL(request.url);
      const [types, ids] = readFilter(request);
      const found = matching(request).filter(
        (item) =>
          (!types || types.includes(item.entityType)) &&
          (!ids || ids.includes(item.id))
      );
      const from = Number(searchParams.get('from') ?? 0);
      searches.push(searchParams.get('q') ?? '');

      return HttpResponse.json({
        hits: {
          total: { value: found.length },
          hits: found
            .slice(from, from + PAGE_SIZE)
            .map((item) => ({ _id: item.id, _source: item })),
        },
        aggregations: {},
      });
    }),
    http.get('/api/v1/search/entityTypeCounts', ({ request }) => {
      const types = matching(request).map(({ entityType }) => entityType);

      return HttpResponse.json({
        hits: { total: { value: types.length }, hits: [] },
        aggregations: {
          entityType: {
            buckets: [...new Set(types)].map((key) => ({
              key,
              doc_count: types.filter((type) => type === key).length,
            })),
          },
        },
      });
    }),
    ...items.map((item) =>
      http.get(`/api/v1/${item.path}/${item.id}`, () => HttpResponse.json(item))
    )
  );

  return searches;
};

const open = async (
  description = '<p>Before.</p>',
  persona = ADMIN,
  items = CATALOG,
  serveMore?: () => void
) => {
  let searches: string[] = [];
  const opened = await openArticle(
    persona,
    makeArticle(1, { displayName: 'PII Handling', description }),
    [],
    () => {
      searches = serveCatalog(items);
      serveMore?.();
    }
  );

  return { ...opened, searches };
};

const field = () => page.getByRole('combobox', { name: 'Search data assets' });
const option = (name: string) =>
  page.getByRole('listbox').getByRole('option', { name });
const options = () => page.getByRole('listbox').getByRole('option');
const card = () => articleBody().getByCSS('[data-type="catalog-item"]');
const withItem = (kind: string, itemId = TABLE.id, assetType = '') =>
  `<p>Before.</p><div data-type="catalog-item" data-kind="${kind}" data-id="${itemId}"${
    assetType && ` data-asset-type="${assetType}"`
  }></div>`;

const addDataAsset = async () => {
  await typeInArticle('{Enter}/data asset{Enter}');

  await expect.element(field()).toHaveFocus();
  await expect.element(options().first()).toBeVisible();
};

describe('Choosing what a catalog block shows', suiteTimeout(120_000), () => {
  beforeEach(() => localStorage.clear());

  test('a new block asks at once, and clicking an item shows it', async () => {
    const { drafts } = await open();
    await addDataAsset();
    await userEvent.click(option('consumers'));

    await expect.element(card()).toHaveTextContent('One row per consumer.');
    await expect.element(card()).toHaveTextContent('Credit Risk');
    await expect
      .element(card().getByRole('link', { name: 'Open consumers' }))
      .toHaveAttribute('target', '_blank');
    await expect
      .poll(() => drafts.saves.at(-1)?.content, AUTOSAVE_WAIT)
      .toContain(
        `<div data-kind="table" data-id="${TABLE.id}" data-type="catalog-item"></div>`
      );
  });

  test('typing asks the server, and Enter picks an AI asset by its own type', async () => {
    const { drafts, searches } = await open();
    await addDataAsset();
    await userEvent.keyboard('credit');

    await expect.element(page.getByText('1 result')).toBeVisible();
    expect(searches.at(-1)).toContain('credit');

    await userEvent.keyboard('{Enter}');

    await expect
      .element(card())
      .toHaveTextContent('Answers questions about credit.');
    await expect
      .poll(() => drafts.saves.at(-1)?.content, AUTOSAVE_WAIT)
      .toContain('data-asset-type="aiApplication"');
  });

  test('what is typed after choosing goes below the block and leaves it alone', async () => {
    const { drafts } = await open();
    await addDataAsset();
    await userEvent.keyboard('{Enter}');

    await expect.element(field()).not.toBeInTheDocument();
    await expect.element(articleBody()).toHaveFocus();

    await userEvent.keyboard('After.');

    await expect
      .poll(() => drafts.saves.at(-1)?.content, AUTOSAVE_WAIT)
      .toMatch(/data-type="catalog-item"><\/div><p>After\.<\/p>$/);
  });

  test('the tabs narrow the list to one type of asset, with the mouse and with Tab', async () => {
    await open();
    await addDataAsset();
    await userEvent.keyboard('{Tab}');

    await expect
      .element(page.getByRole('button', { name: 'Tables' }))
      .toHaveAttribute('aria-pressed', 'true');
    await expect.element(option('risk_overview')).not.toBeInTheDocument();
    await expect.element(option('consumers')).toBeVisible();

    await userEvent.click(
      page.getByRole('button', { name: 'AI Applications' })
    );

    await expect.element(option('CreditAssistant')).toBeVisible();
    await expect.element(option('consumers')).not.toBeInTheDocument();
    await expect.element(field()).toHaveFocus();
  });

  test('what the article already uses comes first', async () => {
    await open(withItem('table', DASHBOARD.id, 'dashboard') + '<p>End.</p>');
    await addDataAsset();
    const used = page.getByRole('group', { name: 'Used in this article' });

    await expect
      .element(used.getByRole('option'))
      .toHaveTextContent('risk_overview');
    await expect.element(options().first()).toHaveTextContent('risk_overview');
    expect(option('risk_overview').elements()).toHaveLength(1);
  });

  test('the arrows reach items that are on the next page', async () => {
    const tables = Array.from({ length: 25 }, (_, index) => ({
      ...TABLE,
      id: id(100 + index),
      name: `loans_${index}`,
      fullyQualifiedName: `Snowflake.raw.bureau.loans_${index}`,
    }));
    await open(undefined, ADMIN, tables);
    await addDataAsset();

    expect(options().elements()).toHaveLength(PAGE_SIZE);

    await userEvent.keyboard('{ArrowUp}');

    await expect.poll(() => options().elements().length).toBe(25);
  });

  test('a search without matches says so, and Escape takes the empty block away', async () => {
    const { drafts } = await open();
    await addDataAsset();
    await userEvent.keyboard('nowhere');

    await expect
      .element(page.getByTestId('catalog-picker'))
      .toHaveTextContent('Nothing in the catalog matches “nowhere”.');

    await userEvent.keyboard('{Escape}');

    await expect.element(articleBody()).toHaveFocus();

    await userEvent.keyboard('Instead');

    await expect
      .poll(() => drafts.saves.at(-1)?.content, AUTOSAVE_WAIT)
      .toBe('<p>Before.</p><p>Instead</p>');
  });

  test('a click elsewhere keeps the empty block, which opens again when clicked', async () => {
    await open();
    await addDataAsset();
    await userEvent.click(articleBody().getByText('Before.'));

    await expect.element(field()).not.toBeInTheDocument();

    await userEvent.click(
      articleBody().getByRole('button', { name: 'Choose a data asset' })
    );
    await userEvent.click(option('consumers'));

    await expect.element(card()).toHaveTextContent('One row per consumer.');
  });

  test('a block can show another item instead', async () => {
    const { drafts } = await open(withItem('table'));
    await userEvent.hover(card());
    await userEvent.click(
      card().getByRole('button', { name: 'Choose another' })
    );
    await userEvent.click(option('risk_overview'));

    await expect.element(card()).toHaveTextContent('risk_overview');
    await expect
      .poll(() => drafts.saves.at(-1)?.content, AUTOSAVE_WAIT)
      .toContain('data-asset-type="dashboard"');
    expect(drafts.saves.at(-1)?.content).not.toContain(TABLE.id);
  });

  test('a metric block offers metrics only, without tabs', async () => {
    await open();
    await typeInArticle('{Enter}/metric{Enter}');

    await expect.element(option('late_rate')).toBeVisible();
    expect(options().elements()).toHaveLength(1);
    await expect
      .element(page.getByRole('button', { name: 'Tables' }))
      .not.toBeInTheDocument();
  });

  test('someone who suggests cannot change what a block shows', async () => {
    await open(withItem('table'));
    await pickMode('Suggesting');

    await expect.element(card()).toHaveTextContent('consumers');
    await expect
      .element(card().getByRole('button', { name: 'Choose another' }))
      .not.toBeInTheDocument();
  });
});

describe('What a catalog block shows', suiteTimeout(120_000), () => {
  beforeEach(() => localStorage.clear());

  const KINDS: Array<[string, Item, string]> = [
    ['table', TABLE, ''],
    ['table', DASHBOARD, 'dashboard'],
    ['table', AI_APPLICATION, 'aiApplication'],
    ['metric', METRIC, ''],
  ];

  test('an editor cannot change what a suggested block shows', async () => {
    const suggestion = makeSuggestion(1, '', withItem('table'), {
      anchor: { quote: '', prefix: '\nBefore.', suffix: '' },
      replacementType: ReplacementType.Blocks,
    });
    await openArticle(
      ADMIN,
      makeArticle(1, { description: '<p>Before.</p>' }),
      [suggestion],
      () => void serveCatalog(CATALOG)
    );

    await expect
      .element(card().getByRole('link', { name: 'Open consumers' }))
      .toBeVisible();
    await expect
      .element(card().getByRole('button', { name: 'Choose another' }))
      .not.toBeInTheDocument();
  });

  test('test results come with the table they are about', async () => {
    await open(withItem('quality'), ADMIN, CATALOG, () =>
      worker.use(
        http.get('/api/v1/dataQuality/testSuites/executionSummary', () =>
          HttpResponse.json({ success: 11, failed: 1, total: 12 })
        )
      )
    );

    await expect.element(card()).toHaveTextContent('consumers');
    await expect.element(card()).toHaveTextContent('11 of 12 tests pass');
  });

  test.each(KINDS)(
    'a deleted item keeps its name but has no link (%s, %o)',
    async (kind, item, assetType) => {
      await open(withItem(kind, item.id, assetType), DENIED_EVERY_OPERATION, [
        { ...item, deleted: true },
      ]);

      await expect.element(card().getByText('Deleted')).toBeVisible();
      await expect.element(card()).toHaveTextContent(item.name);
      expect(card().getByRole('link').elements()).toHaveLength(0);
      await expect
        .element(page.getByTestId('missing-items-note'))
        .not.toBeInTheDocument();
    }
  );

  const refuse = (status: number) => () =>
    worker.use(
      http.get(`/api/v1/tables/${TABLE.id}`, () =>
        HttpResponse.json({ message: 'raw.bureau.consumers' }, { status })
      )
    );

  test.each([
    [403, 'You don’t have access to this item.'],
    [404, 'This item no longer exists.'],
    [500, 'This item can’t be shown right now.'],
  ])(
    'an item answered with %i says why the block is empty, without a name',
    async (status, message) => {
      await open(withItem('table'), DENIED_EVERY_OPERATION, [], refuse(status));

      await expect.element(card()).toHaveTextContent(message);
      await expect.element(card()).not.toHaveTextContent('consumers');
      expect(card().getByRole('button').elements()).toHaveLength(0);
    }
  );

  test('an editor puts another item in place of one that is gone', async () => {
    const { drafts } = await open(
      withItem('table', id(50), 'aiApplication') + '<p>End.</p>',
      ADMIN,
      CATALOG,
      () =>
        worker.use(
          http.get(`/api/v1/aiApplications/${id(50)}`, () =>
            HttpResponse.json({ message: 'not found' }, { status: 404 })
          )
        )
    );
    await userEvent.click(
      card().getByRole('button', { name: 'This item no longer exists.' })
    );
    await userEvent.click(option('consumers'));

    await expect.element(card()).toHaveTextContent('One row per consumer.');
    await expect
      .element(page.getByTestId('missing-items-note'))
      .not.toBeInTheDocument();
    await expect
      .poll(() => drafts.saves.at(-1)?.content, AUTOSAVE_WAIT)
      .toContain(`data-id="${TABLE.id}"`);
    expect(drafts.saves.at(-1)?.content).not.toContain('data-asset-type');
  });

  test('an editor is told which blocks show deleted items', async () => {
    await open(withItem('table') + '<p>After.</p>', ADMIN, [
      { ...TABLE, deleted: true },
    ]);
    const note = page.getByTestId('missing-items-note');

    await expect
      .element(note)
      .toHaveTextContent(
        'A block shows an item that is no longer in the catalog:'
      );

    await userEvent.click(note.getByRole('button', { name: 'consumers' }));

    await expect.element(articleBody()).toHaveFocus();

    await userEvent.keyboard('{Backspace}');

    await expect.element(note).not.toBeInTheDocument();
    await expect.element(articleBody()).toHaveTextContent('After.');
  });
});
