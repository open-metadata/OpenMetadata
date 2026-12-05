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
 * playwright/e2e/Features/CuratedAssets.spec.ts: the Curated Assets card's
 * editor. A rule built there (asset types plus query-builder conditions) is
 * saved into the persona's layout, the card searches with it, and a user on
 * the persona gets the titled card with the matching assets. The search's own
 * matching is the server's: `SearchResourceIT` runs the filter the card sends.
 */
import { http, HttpResponse } from 'msw';
import { afterEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { CURATED_ASSETS_LIST } from '../../../constants/AdvancedSearch.constants';
import { EntityType } from '../../../enums/entity.enum';
import { PageType } from '../../../generated/system/ui/page';
import { WidgetConfig } from '../../../interface/customization.interface';
import { getEntityNameLabel } from '../../../utils/EntityNameUtils';
import { pickOption } from '../advanced-search/queryBuilder';
import {
  DocStore,
  PERSONA_USER,
  savedPage,
  saveLayout,
  serveDocStore,
  switchToPersonaUser,
} from '../customize-page/customizePage';
import { uid } from '../fixtures/entities';
import { ADMIN_USER } from '../fixtures/user';
import { worker } from '../msw';
import { closeToasts } from '../session';
import { suiteTimeout } from '../timeouts';
import {
  openLandingPage,
  openLandingPageEditor,
  serveLandingPage,
  serveWidgetCatalog,
  widgetCell,
} from './landingPage';

const CURATED = 'KnowledgePanel.CuratedAssets';
const ASSET_TYPES = CURATED_ASSETS_LIST.filter(
  (type) => type !== EntityType.ALL
);

/** One asset of each type the card offers, named after its type. */
const ASSETS = ASSET_TYPES.map((type, i) => ({
  id: uid('c0a7ed00', i + 1),
  name: `pw_curated_${type}`,
  displayName: `PW curated ${type}`,
  fullyQualifiedName: `pw.curated.${type}`,
  entityType: type,
  type,
}));

/** Every `entityType` value a query filter's clauses name. */
const entityTypesIn = (filter: unknown): string[] => {
  if (Array.isArray(filter)) {
    return filter.flatMap(entityTypesIn);
  }
  if (filter && typeof filter === 'object') {
    return Object.entries(filter).flatMap(([key, value]) =>
      key === 'entityType' && typeof value === 'string'
        ? [value]
        : entityTypesIn(value)
    );
  }

  return [];
};

/**
 * `/search/query` with a query filter: the assets of the asset types the
 * filter names, as the index answers an `entityType` clause. A filter naming
 * none (another card's, or an "ALL" rule) finds nothing here.
 */
const serveCuratedSearch = () => {
  const searches: URL[] = [];
  worker.use(
    http.get('/api/v1/search/query', ({ request }) => {
      const url = new URL(request.url);
      const filter = JSON.parse(url.searchParams.get('query_filter') ?? '{}');
      if (!url.searchParams.has('query_filter')) {
        return undefined;
      }
      searches.push(url);
      // Other cards exclude column documents with an `entityType` clause of
      // their own; only the Curated Assets card names asset types.
      const types = new Set(
        entityTypesIn(filter).filter((type) => type !== EntityType.TABLE_COLUMN)
      );
      const hits = ASSETS.filter((asset) => types.has(asset.entityType));

      return HttpResponse.json({
        hits: {
          total: { value: hits.length, relation: 'eq' },
          hits: hits.map((asset) => ({
            _index: url.searchParams.get('index'),
            _id: asset.id,
            _source: asset,
          })),
        },
        // The dialog counts the matches per asset type from this.
        aggregations: {
          'sterms#entityType': {
            buckets: [...new Set(hits.map((asset) => asset.entityType))].map(
              (key) => ({
                key,
                doc_count: hits.filter((asset) => asset.entityType === key)
                  .length,
              })
            ),
          },
        },
      });
    })
  );

  return searches;
};

/**
 * Value suggestions (`GET /search/aggregate`): a terms aggregation over the
 * field, narrowed by the `value` regex the widget sends as its `include`.
 * Owners draw on users and teams, Tier on tags; both read these values.
 */
const SUGGESTIONS = [ADMIN_USER.name, 'Tier.Tier1', 'Tier.Tier5'];

const serveSuggestions = () =>
  worker.use(
    http.get('/api/v1/search/aggregate', ({ request }) => {
      const params = new URL(request.url).searchParams;
      const field = params.get('field') ?? '';
      const include = new RegExp(`^${params.get('value') ?? '.*'}$`, 'i');

      return HttpResponse.json({
        hits: { total: { value: 0 }, hits: [] },
        aggregations: {
          [`sterms#${field}`]: {
            buckets: SUGGESTIONS.filter((key) => include.test(key)).map(
              (key) => ({ key, doc_count: 1 })
            ),
          },
        },
      });
    })
  );

const modalTitle = () => page.getByTestId('curated-assets-modal-title');
const rule = (index: number) => page.getByTestId(`query-builder-rule-${index}`);

const pickRuleField = (index: number, field: string) =>
  pickOption(rule(index).getByTestId('advanced-search-field-select'), field, {
    leave: modalTitle,
  });

const pickRuleOperator = (index: number, operator: string) =>
  pickOption(
    rule(index).getByTestId('advanced-search-operator-select'),
    operator,
    { filter: false, leave: modalTitle }
  );

/**
 * Picks `value` among the suggestions a rule's value box fetched for it (a
 * multi-select for Owners, a single one for Tier), as `fillRule` does on
 * Explore's advanced search, then leaves the box.
 */
const pickSuggestedValue = async (index: number, value: string) => {
  const cell = rule(index).getByTestId('advanced-search-value');
  const input = cell.getByRole('combobox');
  await userEvent.fill(input, value);

  await expect.element(input).toHaveAttribute('aria-expanded', 'true');

  await userEvent.click(page.getByCSS(`[role="option"][data-key="${value}"]`));
  await userEvent.click(modalTitle());

  await expect.element(cell).toHaveTextContent(value);
};

/** Opens the default Curated Assets card's editor dialog. */
const openCuratedEditor = async (title: string) => {
  await userEvent.click(
    widgetCell(CURATED)
      .getByTestId('widget-empty-state')
      .getByRole('button', { name: 'Create', exact: true })
  );

  await expect
    .element(page.getByTestId('curated-assets-modal-container'))
    .toBeVisible();

  await userEvent.fill(page.getByTestId('title-input'), title);
};

/** Ticks each asset type in the tree, then closes it on the dialog title. */
const selectAssetTypes = async (types: string[]) => {
  await userEvent.click(page.getByTestId('asset-type-select'));
  const tree = page.getByTestId('asset-type-select-popover');

  await expect.element(tree.getByTestId('tree-node-all')).toBeVisible();

  for (const type of types) {
    await userEvent.click(tree.getByTestId(`tree-node-${type}`));

    await expect
      .element(tree.getByTestId(`checkbox-${type}`))
      .toHaveAttribute('data-selected', 'true');
  }
  if (!types.includes('all')) {
    // Picking every type would select them all as well.
    await expect
      .element(tree.getByTestId('checkbox-all'))
      .not.toHaveAttribute('data-selected', 'true');
  }

  await userEvent.click(modalTitle());

  await expect.element(tree).not.toBeInTheDocument();
};

/**
 * Saves the dialog (the card saves the persona's layout with it) and returns
 * the card's search with the saved rule: it asks for the total hits and
 * carries `clause` (in any case). The dialog's per-type count, still in flight, and the
 * other cards' searches are not it.
 */
const saveCuratedRule = async (searches: URL[], clause: string) => {
  const before = searches.length;

  await expect.element(page.getByTestId('saveButton')).toBeEnabled();

  await userEvent.click(page.getByTestId('saveButton'));

  await expect
    .element(page.getByTestId('curated-assets-modal-container'))
    .not.toBeInTheDocument();

  const isCardSearch = (url: URL) =>
    url.searchParams.get('track_total_hits') === 'true' &&
    (url.searchParams.get('query_filter') ?? '')
      .toLowerCase()
      .includes(clause.toLowerCase());

  await expect.poll(() => searches.slice(before).some(isCardSearch)).toBe(true);

  return searches.slice(before).filter(isCardSearch).at(-1) as URL;
};

/** The card's saved configuration in the persona's document. */
const savedConfig = (store: DocStore) =>
  (
    (savedPage(store, PageType.LandingPage)?.layout ?? []) as WidgetConfig[]
  ).find((widget) => widget.i === CURATED)?.config;

const serve = () => {
  serveLandingPage(PERSONA_USER);
  serveWidgetCatalog();
  const searches = serveCuratedSearch();
  serveSuggestions();
  const store = serveDocStore();

  return { searches, store };
};

describe('Curated Assets widget', suiteTimeout(150_000), () => {
  afterEach(closeToasts);

  test.each(ASSETS.map((asset) => [getEntityNameLabel(asset.type), asset]))(
    '%s with a display name filter',
    async (label, asset) => {
      const { searches, store } = serve();
      const title = `${label} - Display Name Filter`;
      await openLandingPageEditor();

      await openCuratedEditor(title);
      await selectAssetTypes([asset.type]);
      await pickRuleField(0, 'Display Name');
      await pickRuleOperator(0, 'Contains');
      await userEvent.fill(
        rule(0).getByTestId('advanced-search-value').getByRole('textbox'),
        asset.displayName
      );
      // The Contains condition, as SearchResourceIT sends it to the index.
      const contains = JSON.stringify({
        wildcard: {
          'displayName.keyword': { value: `*${asset.displayName}*` },
        },
      });
      const search = await saveCuratedRule(searches, contains);

      expect(search.searchParams.get('index')).toBe('dataAsset');
      expect(
        entityTypesIn(
          JSON.parse(search.searchParams.get('query_filter') ?? '{}')
        )
      ).toEqual([asset.type]);
      await expect
        .element(
          widgetCell(CURATED).getByTestId(`curated-asset-${asset.displayName}`)
        )
        .toBeVisible();
      expect(savedConfig(store)).toMatchObject({
        title,
        resources: [asset.type],
      });

      await switchToPersonaUser();
      await openLandingPage(PERSONA_USER);

      await expect.element(widgetCell(CURATED).getByText(title)).toBeVisible();
      await expect
        .element(
          widgetCell(CURATED).getByTestId(`curated-asset-${asset.displayName}`)
        )
        .toBeVisible();
    }
  );

  test('ALL asset types with a basic filter', async () => {
    const { searches, store } = serve();
    await openLandingPageEditor();

    await openCuratedEditor('All Entity Types - Initial');
    await selectAssetTypes(['all']);
    await pickRuleField(0, 'Deleted');
    await pickRuleOperator(0, 'Is');
    await userEvent.click(
      rule(0).getByTestId('advanced-search-value').getByCSS('label')
    );
    const search = await saveCuratedRule(searches, '"deleted"');

    expect(search.searchParams.get('index')).toBe('all');
    // The saved rule's clause, not an incidental boolean parameter.
    expect(search.searchParams.get('query_filter')).toContain('"deleted"');
    await expect
      .element(widgetCell(CURATED).getByText('All Entity Types - Initial'))
      .toBeVisible();
    expect(savedConfig(store)).toMatchObject({ resources: ['all'] });
  });

  test('several asset types with OR conditions', async () => {
    const { searches } = serve();
    await openLandingPageEditor();

    await openCuratedEditor('Charts and Dashboards Bundle');
    await selectAssetTypes(['chart', 'dashboard']);
    await pickRuleField(0, 'Owners');
    await pickRuleOperator(0, 'Is Set');
    await userEvent.click(page.getByRole('button', { name: 'Add New Field' }));
    await userEvent.click(
      page
        .getByTestId('advanced-search-conjunction')
        .getByTestId('advanced-search-conjunction-or')
    );
    await pickRuleField(1, 'Deleted');
    await pickRuleOperator(1, 'Is');
    await userEvent.click(
      rule(1).getByTestId('advanced-search-value').getByCSS('label')
    );
    const search = await saveCuratedRule(searches, '"deleted"');
    const filter = search.searchParams.get('query_filter') ?? '';

    expect(search.searchParams.get('index')).toBe('dataAsset');
    expect(entityTypesIn(JSON.parse(filter)).sort()).toEqual([
      'chart',
      'dashboard',
    ]);
    expect(filter).toContain('"should"');

    await switchToPersonaUser();
    await openLandingPage(PERSONA_USER);

    await expect
      .element(
        widgetCell(CURATED)
          .getByTestId('curated-assets-rows')
          .getByRole('listitem')
          .first()
      )
      .toBeVisible();
  });

  test('several asset types with AND conditions', async () => {
    const { searches } = serve();
    await openLandingPageEditor();

    await openCuratedEditor('Data Processing Assets');
    await selectAssetTypes(['pipeline', 'topic', 'mlmodel']);
    await pickRuleField(0, 'Deleted');
    await pickRuleOperator(0, 'Is');
    await userEvent.click(
      rule(0).getByTestId('advanced-search-value').getByCSS('label')
    );
    await userEvent.click(page.getByRole('button', { name: 'Add New Field' }));
    await userEvent.click(
      page
        .getByTestId('advanced-search-conjunction')
        .getByTestId('advanced-search-conjunction-and')
    );
    await pickRuleField(1, 'Display Name');
    await pickRuleOperator(1, 'Contains');
    await userEvent.fill(
      rule(1).getByTestId('advanced-search-value').getByRole('textbox'),
      'pw'
    );
    const search = await saveCuratedRule(searches, '*pw*');
    const filter = search.searchParams.get('query_filter') ?? '';

    expect(entityTypesIn(JSON.parse(filter)).sort()).toEqual([
      'mlmodel',
      'pipeline',
      'topic',
    ]);
    expect(filter).toContain('"deleted"');
    expect(filter).toContain('*pw*');
    await expect
      .element(
        widgetCell(CURATED)
          .getByTestId('curated-assets-rows')
          .getByRole('listitem')
          .first()
      )
      .toBeVisible();

    await switchToPersonaUser();
    await openLandingPage(PERSONA_USER);

    await expect
      .element(
        widgetCell(CURATED)
          .getByTestId('curated-assets-rows')
          .getByRole('listitem')
          .first()
      )
      .toBeVisible();
  });

  test('nested conditions over every asset type', async () => {
    const { searches } = serve();
    await openLandingPageEditor();

    await openCuratedEditor('Complex Nested Conditions');
    await selectAssetTypes(['all']);
    await pickRuleField(0, 'Owners');
    await pickRuleOperator(0, 'Any in');
    await pickSuggestedValue(0, ADMIN_USER.name);
    await userEvent.click(page.getByRole('button', { name: 'Add New Field' }));
    await userEvent.click(
      page
        .getByTestId('advanced-search-conjunction')
        .getByTestId('advanced-search-conjunction-or')
    );
    await pickRuleField(1, 'Description Status');
    await pickRuleOperator(1, 'Is');
    await pickOption(
      rule(1).getByTestId('advanced-search-value'),
      'Incomplete',
      {
        filter: false,
        leave: modalTitle,
      }
    );
    await userEvent.click(page.getByRole('button', { name: 'Add New Field' }));
    await pickRuleField(2, 'Tier');
    await pickRuleOperator(2, 'Is Not');
    await pickSuggestedValue(2, 'Tier.Tier5');
    const search = await saveCuratedRule(searches, 'Tier.Tier5');

    expect(search.searchParams.get('index')).toBe('all');
    expect(search.searchParams.get('query_filter')?.toLowerCase()).toContain(
      'tier.tier5'
    );
  });

  // The card falls back to the built-in certified / Tier 1 rule when it has
  // no saved filter, so an unconfigured card is a meaningful one. What must
  // not reach a reader is the editor's "Create" prompt.
  test('an unconfigured card falls back to the built-in rule on the live page', async () => {
    const { store } = serve();
    await openLandingPageEditor();

    await expect
      .element(widgetCell(CURATED).getByTestId('widget-empty-state'))
      .toBeVisible();

    await userEvent.click(page.getByTestId('remove-widget-KnowledgePanel.KPI'));
    await saveLayout('created');

    expect(savedConfig(store)).toBeUndefined();

    await switchToPersonaUser();
    await openLandingPage(PERSONA_USER);

    await expect
      .element(widgetCell(CURATED).getByText('Rule', { exact: true }))
      .toBeVisible();
    await expect
      .element(widgetCell(CURATED).getByTestId('widget-empty-state'))
      .not.toBeInTheDocument();
  });
});
