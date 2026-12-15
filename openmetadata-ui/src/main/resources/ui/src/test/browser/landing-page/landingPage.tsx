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
import { http, HttpResponse } from 'msw';
import { expect } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { Document } from '../../../generated/entity/docStore/document';
import { Persona } from '../../../generated/entity/teams/persona';
import { User } from '../../../generated/entity/teams/user';
import { PERSONA } from '../customize-page/customizePage';
// Registers the `getByCSS` locator.
import '../entity-matrix/entityMatrix';
import { uid } from '../fixtures/entities';
import { cursorPage } from '../fixtures/paging';
import { ADMIN_USER } from '../fixtures/user';
import { EMPTY_LIST, worker } from '../msw';
import { networkIdle } from '../network';
import { RenderAppOptions } from '../renderWithApp';
import { renderWithToasts } from '../session';
import { scaled } from '../timeouts';

/**
 * The widgets `DEFAULT_LANDING_PAGE_LAYOUT` puts on the page, in its order.
 * Written out rather than read from the source, as the Playwright spec does:
 * the check is that the page holds all thirteen cards, and a list read from
 * the layout would agree with it if a widget left the layout by mistake.
 */
export const DEFAULT_LAYOUT_WIDGETS = [
  'KnowledgePanel.PlatformHealth',
  'KnowledgePanel.DataEstate',
  'KnowledgePanel.TotalAssets',
  'KnowledgePanel.MyTask',
  'KnowledgePanel.PipelineStatus',
  'KnowledgePanel.ActivityFeed',
  'KnowledgePanel.YoursAndFollowed',
  'KnowledgePanel.KnowledgeCenter',
  'KnowledgePanel.CuratedAssets',
  'KnowledgePanel.DataQuality',
  'KnowledgePanel.Domains',
  'KnowledgePanel.DataProducts',
  'KnowledgePanel.KPI',
];

export const DAY_MS = 24 * 60 * 60 * 1000;
export const CHARTS_PATH =
  '/api/v1/analytics/dataInsights/system/charts/listChartData';

/** A search response with no hits, as the index answers an empty query. */
export const NO_HITS = {
  hits: { total: { value: 0, relation: 'eq' }, hits: [] },
  aggregations: {},
};

/**
 * What the landing page's widgets read, each answered as the server answers
 * an estate with nothing in it. A test adds its own handler for the endpoint
 * it asserts on: `worker.use` puts the newest handler first.
 */
export const serveLandingPage = (user: User = ADMIN_USER) =>
  worker.use(
    http.get('/api/v1/users/name/:name', () => HttpResponse.json(user)),
    http.get('/api/v1/services/overview', () =>
      HttpResponse.json({
        counts: {},
        data: [],
        healthCounts: {},
        paging: { total: 0 },
        total: 0,
      })
    ),
    http.get('/api/v1/pipelines/summary', () => HttpResponse.json(EMPTY_LIST)),
    http.get('/api/v1/search/query', () => HttpResponse.json(NO_HITS)),
    http.get('/api/v1/domains/assets/counts', () => HttpResponse.json({})),
    http.get('/api/v1/dataProducts/assets/counts', () => HttpResponse.json({})),
    http.get(CHARTS_PATH, ({ request }) =>
      HttpResponse.json(
        Object.fromEntries(
          (new URL(request.url).searchParams.get('chartNames') ?? '')
            .split(',')
            .map((name) => [name, { results: [] }])
        )
      )
    ),
    http.get('/api/v1/kpi', () => HttpResponse.json(EMPTY_LIST)),
    http.get('/api/v1/tasks/assigned', () => HttpResponse.json(EMPTY_LIST)),
    http.get('/api/v1/metadata/types/customProperties', () =>
      HttpResponse.json({})
    )
  );

/** The cell holding a widget on the landing page or in the editor. */
export const widgetCell = (key: string) => page.getByTestId(key);

/**
 * Mounts the signed-in app on the home page. The viewport is tall enough for
 * every default widget's deferred slot to be on screen, so each one mounts.
 */
export const openLandingPage = async (
  user: User = ADMIN_USER,
  options?: RenderAppOptions
) => {
  await page.viewport(1440, 4000);
  await renderWithToasts('/my-data', user, options);

  await expect
    .element(page.getByTestId('home-landing-page'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();
};

/** Picks a value from a topic card's range or scope filter (a core Select). */
export const pickFilter = async (
  widget: ReturnType<typeof widgetCell>,
  filterTestId: string,
  value: string
) => {
  await userEvent.click(widget.getByTestId(filterTestId));
  await userEvent.click(page.getByRole('listbox').getByTestId(value));
};

/** The window a chart or KPI request asks for, in days. */
export const windowDays = (url: URL, start = 'start', end = 'end') =>
  (Number(url.searchParams.get(end)) - Number(url.searchParams.get(start))) /
  DAY_MS;

/**
 * The widget documents the server seeds (`json/data/document/docs`), read
 * from the seed files themselves so a new widget is offered here as it is in
 * production.
 */
const SEEDED_WIDGETS = Object.values(
  import.meta.glob<Document>(
    '../../../../../../../../../openmetadata-service/src/main/resources/json/data/document/docs/*.json',
    { eager: true, import: 'default' }
  )
).map((doc, i) => ({ ...doc, id: uid('d0c5eed0', i + 1) }));

/** `GET /docStore?fqnPrefix=KnowledgePanel`: the Add Widget picker's catalog. */
export const serveWidgetCatalog = () =>
  worker.use(
    http.get('/api/v1/docStore', ({ request }) => {
      const url = new URL(request.url);
      const prefix = url.searchParams.get('fqnPrefix') ?? '';

      return HttpResponse.json(
        cursorPage(
          SEEDED_WIDGETS.filter((doc) =>
            doc.fullyQualifiedName.startsWith(prefix)
          ),
          url
        )
      );
    })
  );

/** Opens the persona's home page editor and waits for its grid. */
export const openLandingPageEditor = async (
  p: Persona = PERSONA,
  options?: RenderAppOptions
) => {
  await page.viewport(1440, 4000);
  await renderWithToasts(
    `/customize-page/${p.fullyQualifiedName}/LandingPage`,
    undefined,
    options
  );

  await expect
    .element(page.getByTestId('customize-landing-page-header'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();
  await expect
    .element(widgetCell('KnowledgePanel.PlatformHealth'))
    .toBeVisible();
  // The grid paints before the persona's document is read; a save or reset
  // before then is dropped (`CustomizablePage` has no document to write).
  await networkIdle();
};

/** Removes a widget from the editor's grid with its header button. */
export const removeWidget = async (key: string) => {
  await userEvent.click(
    widgetCell(key).getByCSS(`[data-testid^="remove-widget-${key}"]`)
  );

  await expect.element(widgetCell(key)).not.toBeInTheDocument();
};

/** The Add Widget picker, opened from the editor's header. */
export const openWidgetPicker = async () => {
  await userEvent.click(
    page
      .getByTestId('customize-landing-page-header')
      .getByTestId('add-widget-button')
  );
  const picker = page.getByRole('dialog', { name: 'Customize Home' });

  await expect
    .element(picker.getByTestId('sidebar-option-KnowledgePanel.DataEstate'))
    .toBeVisible();

  return picker;
};

/** Adds a widget from the picker and waits for it on the grid. */
export const addWidget = async (key: string) => {
  const picker = await openWidgetPicker();
  await userEvent.click(picker.getByTestId(key));
  await userEvent.click(picker.getByTestId('apply-btn'));

  await expect.element(picker).not.toBeInTheDocument();
  await expect.element(widgetCell(key)).toBeVisible();
};
