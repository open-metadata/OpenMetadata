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
 * playwright/e2e/Features/AIMode/GlobalSearch.spec.ts: the AI-mode global
 * search (⌘K) opens each hit's own page, hands its query and sort to
 * Explore, and offers a search that opened a result, and a page the user
 * visited, again after a reload. Recents live in the browser's storage, so a
 * reload is an unmount and a fresh mount. That the index finds the entities
 * is the search server's concern.
 */
import { groupBy } from 'lodash';
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, test } from 'vitest';
import { cleanup } from 'vitest-browser-react';
import { page, userEvent } from 'vitest/browser';
import AppRouter from '../../../components/AppRouter/AppRouter';
import { DefaultAppMode } from '../../../generated/api/configuration/appConfiguration';
import {
  CONFIG_MODE_TO_RUNTIME,
  useAppModeStore,
} from '../../../hooks/useAppMode';
import { serveExplore } from '../advanced-search/queryBuilder';
import {
  serveDomainPages,
  serveEmptySearch,
  waitForDomainHeader,
} from '../domains/domainPage';
import { entityConfig, mountEntityPage } from '../entity-matrix/entityMatrix';
import { DOMAINS } from '../fixtures/domains';
import { uid } from '../fixtures/entities';
import { ADMIN } from '../fixtures/personas';
import { SearchCorpus, serveSearch } from '../fixtures/search';
import { makeTable, TABLE_FQN } from '../fixtures/table';
import { glossaryOf, serveGlossaryPage } from '../glossary/glossaryPage';
import { serveLandingPage } from '../landing-page/landingPage';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { currentUrl } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import { mountApp, serveShellChrome } from './appMode';

const GLOSSARY = glossaryOf('PW_GS_Glossary', 1);
const TERM_NAME = 'pwgsterm';
const TERM = {
  id: uid('4f5a6b7c', 1),
  name: TERM_NAME,
  displayName: TERM_NAME,
  fullyQualifiedName: `${GLOSSARY.fullyQualifiedName}.${TERM_NAME}`,
  entityType: 'glossaryTerm',
};
const [DOMAIN] = DOMAINS;
const TABLE = {
  ...makeTable({
    id: uid('4f5a6b7c', 2),
    name: '0pwgstable',
    displayName: '0pwgstable',
    fullyQualifiedName: 'pw_gs_service.db.schema.0pwgstable',
  }),
  entityType: 'table',
};

const DOMAIN_DOC = { ...DOMAIN, entityType: 'domain' };

/**
 * Data assets are the `dataAsset` alias; `all` holds every type. Every other
 * type is searched on its own index (ADR:2026-12-14-ai-mode-global-search-shows-sections-as-they-land).
 */
const CORPUS: SearchCorpus = {
  dataAsset: [TABLE],
  table: [TABLE],
  glossaryTerm: [TERM],
  domain: [DOMAIN_DOC],
  all: [TABLE, TERM, DOMAIN_DOC],
};

/**
 * What the search modal reads: hits from `CORPUS` (narrowed by each
 * request's entity-type filter), per index, the entity-type counts its
 * tabs come from, and no values for the Data assets tab's filters. A
 * destination page's handlers answer some searches too, so a test serves
 * this again before searching on such a page.
 */
const serveGlobalSearch = () => {
  const searches = serveSearch(CORPUS, undefined, { applyQueryFilter: true });
  worker.use(
    http.get('/api/v1/search/aggregate', () =>
      HttpResponse.json({
        hits: { total: { value: 0 }, hits: [] },
        aggregations: {},
      })
    ),
    http.get('/api/v1/search/entityTypeCounts', ({ request }) => {
      const params = new URL(request.url).searchParams;
      const term = (params.get('q') ?? '').replace(/\*/g, '').toLowerCase();
      const docs = (params.get('index') ?? '')
        .split(',')
        .flatMap((index) => CORPUS[index] ?? [])
        .filter((doc) => doc.name.toLowerCase().includes(term));
      const buckets = Object.entries(groupBy(docs, 'entityType')).map(
        ([key, ofType]) => ({ key, doc_count: ofType.length })
      );

      return HttpResponse.json({
        hits: { total: { value: docs.length }, hits: [] },
        aggregations: { 'sterms#entityType': { buckets } },
      });
    })
  );

  return searches;
};

const modal = () => page.getByTestId('global-search-modal');
const row = (id: string) => page.getByTestId(`global-search-row-${id}`);

const openSearch = async () => {
  await userEvent.keyboard('{Control>}k{/Control}');
  const input = page.getByTestId('global-search-input');

  await expect.element(input).toHaveFocus();

  return input;
};

/** Types `text` and waits until the debounced search has answered with `hit`. */
const searchFor = async (text: string, hit: string) => {
  const input = await openSearch();
  await userEvent.fill(input, text);

  await expect.element(row(hit)).toBeVisible();

  await networkIdle();
};

const expectOnPage = async (path: string) => {
  await expect.poll(() => decodeURIComponent(currentUrl())).toBe(path);
  await expect.element(modal()).not.toBeInTheDocument();
};

const waitForTermHeader = async () => {
  await expect
    .element(page.getByTestId('entity-header-name'), {
      timeout: scaled(60_000),
    })
    .toHaveTextContent(TERM_NAME);

  await networkIdle();
};

const mountHome = async () => {
  mountApp('/', DefaultAppMode.AI);

  await expect
    .element(page.getByTestId('home-landing-page'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();

  await networkIdle();
};

describe('AI mode global search', suiteTimeout(150_000), () => {
  beforeEach(() => {
    serveShellChrome();
    // The home page's widgets, each as for an empty estate.
    serveLandingPage();
  });

  test('glossary term and domain hits open their own pages', async () => {
    let searches = serveGlobalSearch();
    await mountHome();

    await searchFor(TERM_NAME, TERM.id);

    expect(
      searches.some(
        (q) => q.get('index') === 'glossaryTerm' && q.get('q') === TERM_NAME
      )
    ).toBe(true);

    serveGlossaryPage([{ glossary: GLOSSARY, terms: [{ name: TERM_NAME }] }]);
    await userEvent.click(row(TERM.id));

    await expectOnPage(`/glossary/${TERM.fullyQualifiedName}`);
    await waitForTermHeader();

    // The term page answers `index=all` searches itself.
    searches = serveGlobalSearch();
    await searchFor(DOMAIN.name, DOMAIN.id);

    expect(
      searches.some(
        (q) => q.get('index') === 'domain' && q.get('q') === DOMAIN.name
      )
    ).toBe(true);

    // The domain page's tab counts: none.
    serveEmptySearch();
    serveDomainPages([DOMAIN]);
    await userEvent.click(row(DOMAIN.id));

    await expectOnPage(`/domain/${DOMAIN.fullyQualifiedName}`);
    await waitForDomainHeader(DOMAIN);
  });

  test('Explore opens with the query and sort picked in search', async () => {
    serveGlobalSearch();
    await mountHome();
    await searchFor(TABLE.name, TABLE.id);

    await userEvent.click(page.getByTestId('global-search-tab-assets'));

    await expect
      .element(page.getByTestId('global-search-tab-assets'))
      .toHaveAttribute('aria-selected', 'true');
    await expect.element(row(TABLE.id)).toBeVisible();

    await userEvent.click(page.getByTestId('sorting-dropdown-label'));
    await userEvent.click(
      page.getByTestId('sort-option-displayName.keyword-asc')
    );

    await expect.element(page.getByRole('menu')).not.toBeInTheDocument();
    await expect.element(row(TABLE.id)).toBeVisible();

    await networkIdle();

    const explore = serveExplore({
      corpus: { dataAsset: [TABLE], table: [TABLE] },
      counts: { table: 1 },
    });
    // Explore opens its first result in the summary panel.
    worker.use(
      http.get(`/api/v1/tables/name/${TABLE.fullyQualifiedName}`, () =>
        HttpResponse.json(TABLE)
      )
    );
    await userEvent.click(page.getByTestId('global-search-footer-action'));

    await expect
      .poll(() => Object.fromEntries(new URLSearchParams(location.search)))
      .toEqual(
        expect.objectContaining({
          search: TABLE.name,
          sort: 'displayName.keyword',
          sortOrder: 'asc',
        })
      );
    await expect
      .element(
        page.getByTestId(`table-data-card_${TABLE.fullyQualifiedName}`),
        {
          timeout: scaled(60_000),
        }
      )
      .toBeVisible();
    await expect.element(modal()).not.toBeInTheDocument();

    expect(
      explore.searches.some(
        (q) =>
          q.get('q')?.includes(TABLE.name) &&
          q.get('sort_field') === 'displayName.keyword' &&
          q.get('sort_order') === 'asc'
      )
    ).toBe(true);
  });

  test('a search that opened a result comes back as a recent search', async () => {
    serveGlobalSearch();
    await mountHome();
    await searchFor(TERM_NAME, TERM.id);

    serveGlossaryPage([{ glossary: GLOSSARY, terms: [{ name: TERM_NAME }] }]);
    await userEvent.click(row(TERM.id));

    await expectOnPage(`/glossary/${TERM.fullyQualifiedName}`);
    await waitForTermHeader();

    const url = currentUrl();
    await cleanup();
    mountApp(url, DefaultAppMode.AI);
    await waitForTermHeader();

    // The term page answers `index=all` searches itself.
    const searches = serveGlobalSearch();
    const input = await openSearch();
    await userEvent.click(row(TERM_NAME));

    await expect.element(input).toHaveValue(TERM_NAME);
    await expect.element(row(TERM.id)).toBeVisible();

    expect(searches.some((q) => q.get('q') === TERM_NAME)).toBe(true);
  });

  test('a page the user visited opens again from recently viewed', async () => {
    useAppModeStore.setState({
      currentMode: CONFIG_MODE_TO_RUNTIME[DefaultAppMode.AI],
    });
    const { server } = await mountEntityPage(entityConfig('Table'), ADMIN, {
      router: <AppRouter />,
    });
    const { id } = server.current();
    await networkIdle();

    await cleanup();
    await mountHome();
    await openSearch();
    await userEvent.click(row(id));

    await expectOnPage(`/table/${TABLE_FQN}`);

    await expect
      .element(page.getByTestId('data-assets-header'), {
        timeout: scaled(60_000),
      })
      .toBeVisible();
  });
});
