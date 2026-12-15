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
 * The "Persona customization" flows of
 * playwright/e2e/Features/CustomizeDetailPage.spec.ts, and the Knowledge
 * Graph race of CustomizeTabWidgetKgRace.spec.ts. An admin customizes a
 * persona's details page for an asset type (removing a widget, hiding a tab,
 * adding a tab with a widget, renaming or reordering tabs) and saves it; a
 * user on that persona then opens an asset of that type and gets the
 * customized page. Real pages; only the network is mocked, and the persona's
 * document is kept in memory the way DocStoreResource keeps it, so the asset
 * page renders exactly what the customize page saved.
 */
import { http, HttpResponse } from 'msw';
import { afterEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { Page, PageType, Tab } from '../../../generated/system/ui/page';
import { useApplicationConfig } from '../../../hooks/useApplicationConfig';
import i18next from '../../../utils/i18next/LocalUtil';
import localUtilClassBase from '../../../utils/i18next/LocalUtilClassBase';
import {
  entityConfig,
  EntityLike,
  mountEntityPage,
  PageConfig,
} from '../entity-matrix/entityMatrix';
import { serviceConfigOf } from '../entity-matrix/serviceEntity.contract';
import { DATA_PRODUCTS, DOMAINS } from '../fixtures/domains';
import { serveEntity } from '../fixtures/entityPage';
import { serveEmptyLists } from '../fixtures/hierarchy';
import { ADMIN } from '../fixtures/personas';
import { glossaryOf, serveGlossaryPage } from '../glossary/glossaryPage';
import { EMPTY_LIST, worker } from '../msw';
import { renderApp, RenderAppOptions } from '../renderWithApp';
import { closeToasts } from '../session';
import { scaled, suiteTimeout } from '../timeouts';
import {
  DocStore,
  openCustomizeUI,
  PERSONA_USER,
  savedPage,
  saveLayout,
  serveDocStore,
  switchToPersonaUser,
} from './customizePage';

const AS_PERSONA_USER = { ...ADMIN, user: PERSONA_USER };

const API_COLLECTION: PageConfig = {
  url: '/apiCollection/pw_api_service.pw_api_collection',
  endpoint: 'apiCollections',
  make: (): EntityLike => ({
    id: '00000000-0000-4000-8000-0000000a9c01',
    name: 'pw_api_collection',
    displayName: 'PW API Collection',
    description: '',
  }),
  serveExtras: () => serveEmptyLists(['/api/v1/apiEndpoints']),
};

const GLOSSARY = glossaryOf('PW_Glossary', 1);
const TERM_FQN = `${GLOSSARY.fullyQualifiedName}.PW_Term`;

interface Customized {
  /** The option's name on the Customize UI tab. */
  label: string;
  category: 'Data Assets' | 'Governance';
  pageType: PageType;
  /** The editor's tabs before any customization, in order. */
  tabs: string[];
  /** Opens an asset of this type as the persona's user. */
  open: () => Promise<unknown>;
  /**
   * Description is the only widget in the first tab's left panel, which
   * keeps at least one widget, so removing it is refused.
   */
  descriptionKept?: boolean;
}

const asset = (
  label: string,
  pageType: PageType,
  tabs: string[],
  config: PageConfig
): Customized => ({
  label,
  category: 'Data Assets',
  pageType,
  tabs,
  open: () => mountEntityPage(config, AS_PERSONA_USER),
});

/** Opens a governance page as the persona's user, once its tabs are up. */
const openAsPersonaUser = async (url: string, serve: () => void) => {
  serve();
  await renderApp(url, PERSONA_USER);

  await expect
    .element(page.getByRole('tablist').first(), { timeout: scaled(60_000) })
    .toBeVisible();
};

const serveGlossary = () =>
  serveGlossaryPage([{ glossary: GLOSSARY, terms: [{ name: 'PW_Term' }] }]);

/** The asset, sub-domain and data product counts a domain page searches for: none. */
const serveNoSearchHits = () =>
  worker.use(
    http.get('/api/v1/search/query', () =>
      HttpResponse.json({
        hits: { total: { value: 0, relation: 'eq' }, hits: [] },
        aggregations: {},
      })
    )
  );

const DOMAIN_URL = `/domain/${DOMAINS[0].fullyQualifiedName}`;
const serveDomain = () => {
  serveNoSearchHits();
  serveEntity('domains', DOMAINS[0]);
};

const [PRODUCT] = DATA_PRODUCTS;
const serveDataProduct = () => {
  serveNoSearchHits();
  serveEntity('dataProducts', PRODUCT);
  worker.use(
    http.get('/api/v1/dataProducts/name/:fqn/portsView', () => {
      const none = { data: [], paging: { total: 0 } };

      return HttpResponse.json({
        entity: { id: PRODUCT.id, type: 'dataProduct' },
        inputPorts: none,
        outputPorts: none,
      });
    })
  );
};

const DATA_ASSETS: Customized[] = [
  asset(
    'Table',
    PageType.Table,
    [
      'schema',
      'activity_feed',
      'sample_data',
      'table_queries',
      'profiler',
      'lineage',
      'dbt',
      'view_definition',
      'contract',
      'custom_properties',
    ],
    entityConfig('Table')
  ),
  asset(
    'Topic',
    PageType.Topic,
    [
      'schema',
      'activity_feed',
      'sample_data',
      'config',
      'lineage',
      'contract',
      'custom_properties',
    ],
    entityConfig('Topic')
  ),
  asset(
    'Dashboard',
    PageType.Dashboard,
    ['details', 'activity_feed', 'lineage', 'contract', 'custom_properties'],
    entityConfig('Dashboard')
  ),
  asset(
    'Ml Model',
    PageType.MlModel,
    [
      'features',
      'activity_feed',
      'details',
      'lineage',
      'contract',
      'custom_properties',
    ],
    entityConfig('MlModel')
  ),
  asset(
    'Pipeline',
    PageType.Pipeline,
    [
      'tasks',
      'activity_feed',
      'executions',
      'lineage',
      'contract',
      'custom_properties',
    ],
    entityConfig('Pipeline')
  ),
  asset(
    'Dashboard Data Model',
    PageType.DashboardDataModel,
    ['model', 'activity_feed', 'lineage', 'contract', 'custom_properties'],
    entityConfig('DashboardDataModel')
  ),
  asset(
    'API Collection',
    PageType.APICollection,
    ['apiEndpoint', 'activity_feed', 'contract', 'custom_properties'],
    API_COLLECTION
  ),
  asset(
    'Search Index',
    PageType.SearchIndex,
    [
      'fields',
      'activity_feed',
      'sample_data',
      'lineage',
      'contract',
      'search-index-settings',
      'custom_properties',
    ],
    entityConfig('SearchIndex')
  ),
  asset(
    'Container',
    PageType.Container,
    [
      'schema',
      'children',
      'sample_data',
      'activity_feed',
      'lineage',
      'contract',
      'custom_properties',
    ],
    entityConfig('Container')
  ),
  asset(
    'Database',
    PageType.Database,
    ['schemas', 'activity_feed', 'contract', 'custom_properties'],
    serviceConfigOf('Database')
  ),
  asset(
    'Database Schema',
    PageType.DatabaseSchema,
    [
      'table',
      'stored_procedure',
      'activity_feed',
      'contract',
      'custom_properties',
    ],
    serviceConfigOf('DatabaseSchema')
  ),
  asset(
    'Stored Procedure',
    PageType.StoredProcedure,
    ['code', 'activity_feed', 'lineage', 'contract', 'custom_properties'],
    entityConfig('StoredProcedure')
  ),
  asset(
    'API Endpoint',
    PageType.APIEndpoint,
    ['schema', 'activity_feed', 'lineage', 'contract', 'custom_properties'],
    entityConfig('ApiEndpoint')
  ),
];

const GOVERNANCE: Customized[] = [
  {
    label: 'Domain',
    category: 'Governance',
    pageType: PageType.Domain,
    tabs: [
      'documentation',
      'subdomains',
      'data_products',
      'activity_feed',
      'assets',
      'custom_properties',
      'data_observability',
    ],
    open: () => openAsPersonaUser(DOMAIN_URL, serveDomain),
    descriptionKept: true,
  },
  {
    label: 'Data Product',
    category: 'Governance',
    pageType: PageType.DataProduct,
    tabs: [
      'documentation',
      'activity_feed',
      'input_output_ports',
      'assets',
      'contract',
      'data_observability',
      'custom_properties',
    ],
    open: () =>
      openAsPersonaUser(
        `/dataProduct/${PRODUCT.fullyQualifiedName}`,
        serveDataProduct
      ),
    descriptionKept: true,
  },
  {
    label: 'Glossary',
    category: 'Governance',
    pageType: PageType.Glossary,
    tabs: ['terms', 'review', 'relations_graph', 'activity_feed'],
    open: () =>
      openAsPersonaUser(
        `/glossary/${GLOSSARY.fullyQualifiedName}`,
        serveGlossary
      ),
  },
  {
    label: 'Glossary Term',
    category: 'Governance',
    pageType: PageType.GlossaryTerm,
    tabs: [
      'overview',
      'glossary_terms',
      'assets',
      'activity_feed',
      'relations_graph',
      'custom_properties',
      'data_observability',
    ],
    open: () => openAsPersonaUser(`/glossary/${TERM_FQN}`, serveGlossary),
  },
];

const byLabel = (label: string) =>
  [...DATA_ASSETS, ...GOVERNANCE].find((type) => type.label === label) ??
  DATA_ASSETS[0];

/** What AppRoot runs on start: loads the theme and system config into the store. */
const ApplicationConfig = () => {
  useApplicationConfig();

  return null;
};

const tabCard = () => page.getByTestId('customize-tab-card');
const editorTab = (id: string) => tabCard().getByTestId(`tab-${id}`);

const tabIds = () =>
  [...tabCard().element().querySelectorAll('[data-testid^="tab-"]')].map(
    (tab) => tab.getAttribute('data-testid')?.replace(/^tab-/, '')
  );

/**
 * Serves the persona and its document, then walks Customize UI > category >
 * type to the editor, as the admin does.
 */
const openEditor = async (
  { category, label }: Customized,
  options?: RenderAppOptions
) => {
  const store = serveDocStore();
  worker.use(
    // The editor previews each widget on placeholder data; column widgets
    // ask for the columns of an asset that does not exist, and the glossary
    // editors list terms: none.
    http.get(/\/api\/v1\/.+\/name\/[^/]+\/columns$/, () =>
      HttpResponse.json({ code: 404 }, { status: 404 })
    ),
    http.get('/api/v1/glossaryTerms', () => HttpResponse.json(EMPTY_LIST))
  );
  const picker = await openCustomizeUI(category, options);
  await userEvent.click(picker.getByText(label, { exact: true }));

  await expect.element(tabCard(), { timeout: scaled(60_000) }).toBeVisible();

  return store;
};

const removeDescriptionWidget = async ({ descriptionKept }: Customized) => {
  const description = page.getByCSS('#KnowledgePanel\\.Description');
  await userEvent.click(description.getByTestId('remove-widget-button'));

  if (descriptionKept) {
    await expect
      .element(page.getByText('At least one widget has to stay in this panel.'))
      .toBeVisible();
  }

  await (descriptionKept
    ? expect.element(description).toBeVisible()
    : expect.element(description).not.toBeInTheDocument());
};

/** Adds a tab named `name` holding only a Description widget. */
const addTabWithDescription = async (name: string) => {
  await userEvent.click(page.getByRole('button', { name: 'Add tab' }));
  await userEvent.fill(page.getByTestId('add-tab-input'), name);
  await userEvent.click(
    page.getByRole('dialog').getByRole('button', { name: 'Add' })
  );

  // The dialog animates out over the editor; a click during that exit can be
  // lost, and the Add Widget modal then never opens (a CI run hung on exactly
  // that). Touch the editor only once the dialog is gone.
  await expect.element(page.getByRole('dialog')).not.toBeInTheDocument();
  await expect.element(editorTab(name)).toBeVisible();
  await expect
    .element(page.getByText(`Customize ${name} Widgets`))
    .toBeVisible();

  await userEvent.click(
    page
      .getByTestId('ExtraWidget.EmptyWidgetPlaceholder')
      .getByTestId('add-widget-button')
  );
  const modal = page.getByTestId('add-widget-modal');

  await expect.element(modal).toBeVisible();

  await userEvent.click(modal.getByTestId('Description-widget'));
  await userEvent.click(modal.getByTestId('add-widget-button'));

  await expect
    .element(page.getByTestId('widget-info-tabs'))
    .not.toBeInTheDocument();
};

type Widget = { i: string; children?: Widget[] };

/** Every widget key in a tab, left-panel widgets included. */
const widgetKeys = (tab?: Tab): string[] => {
  const walk = (layout: Widget[] = []): string[] =>
    layout.flatMap((widget) => [widget.i, ...walk(widget.children)]);

  return walk(tab?.layout as Widget[]);
};

const isDescription = (key: string) =>
  key.startsWith('KnowledgePanel.Description');

const expectSaved = (
  store: DocStore,
  type: Customized,
  hidden?: string
): Page | undefined => {
  const saved = savedPage(store, type.pageType);
  const custom = saved?.tabs?.find((tab) => tab.name === 'Custom Tab');

  expect(store.creates).toHaveLength(1);
  expect(saved?.tabs?.map((tab) => tab.id)).not.toContain(hidden);
  expect(custom?.editable).toBe(true);
  expect(widgetKeys(custom)).toEqual([
    expect.stringMatching(/^KnowledgePanel\.Description/),
  ]);
  expect(widgetKeys(saved?.tabs?.[0]).some(isDescription)).toBe(
    Boolean(type.descriptionKept)
  );

  return saved;
};

const expectCustomTabWithDescription = async () => {
  await userEvent.click(page.getByRole('tab', { name: 'Custom Tab' }));

  await expect
    .element(page.getByTestId(/^KnowledgePanel\.Description-/))
    .toBeVisible();
};

/** Opens the Rename dialog of the editor's tab `id` and renames it. */
const renameTab = async (id: string, name: string) => {
  await userEvent.click(editorTab(id));
  await userEvent.click(page.getByRole('menuitem', { name: 'Rename' }));
  const input = page.getByRole('dialog').getByRole('textbox');
  await userEvent.clear(input);
  await userEvent.fill(input, name);
  await userEvent.click(
    page.getByRole('dialog').getByRole('button', { name: 'Ok' })
  );

  await expect.element(page.getByRole('dialog')).not.toBeInTheDocument();
  await expect.element(editorTab(id)).toHaveTextContent(name);
};

describe('A persona’s customized details page', suiteTimeout(150_000), () => {
  afterEach(closeToasts);

  test.each(DATA_ASSETS)(
    '$label: the persona’s user gets the saved tabs and widgets',
    async (type) => {
      const store = await openEditor(type);

      expect(tabIds()).toEqual(type.tabs);

      await removeDescriptionWidget(type);
      await userEvent.click(editorTab('custom_properties'));
      await userEvent.click(page.getByText('Hide', { exact: true }));
      await addTabWithDescription('Custom Tab');
      await saveLayout('created');

      expectSaved(store, type, 'custom_properties');

      await switchToPersonaUser();
      await type.open();

      // The page opens on its first tab as saved: its other widgets, without
      // the Description widget the admin removed.
      await expect
        .element(page.getByTestId('KnowledgePanel.Tags'))
        .toBeVisible();
      await expect
        .element(page.getByTestId('asset-description-container'))
        .not.toBeInTheDocument();

      await expectCustomTabWithDescription();

      await expect
        .element(page.getByRole('tab', { name: 'Custom Properties' }))
        .not.toBeInTheDocument();
    }
  );

  test.each(GOVERNANCE)(
    '$label: the persona’s user gets the saved tabs and widgets',
    async (type) => {
      const store = await openEditor(type);

      expect(tabIds()).toEqual(type.tabs);

      await removeDescriptionWidget(type);
      await addTabWithDescription('Custom Tab');
      await saveLayout('created');

      expectSaved(store, type);

      await switchToPersonaUser();
      await type.open();
      await expectCustomTabWithDescription();
    }
  );

  test('a renamed Table tab keeps its name in any language; the others are translated', async () => {
    const table = byLabel('Table');
    const store = await openEditor(table);
    await renameTab('sample_data', 'Sample Data Updated');
    await saveLayout('created');

    expect(
      savedPage(store, PageType.Table)?.tabs?.find(
        (tab) => tab.id === 'sample_data'
      )?.displayName
    ).toBe('Sample Data Updated');

    await switchToPersonaUser();
    // NavBar's language menu: load the locale, switch, reload the page.
    await localUtilClassBase.loadLocales('fr-FR');
    await i18next.changeLanguage('fr-FR');
    try {
      await table.open();

      await expect
        .element(page.getByRole('tab', { name: 'Sample Data Updated' }))
        .toBeVisible();
      await expect
        .element(page.getByRole('tab', { name: 'Colonnes' }))
        .toBeVisible();
      await expect
        .element(page.getByRole('tab', { name: "Flux d'Activité & Tâches" }))
        .toBeVisible();
    } finally {
      await i18next.changeLanguage('en-US');
    }
  });

  test('a renamed Domain tab shows its new name, the others their own', async () => {
    const store = await openEditor(byLabel('Domain'));
    await renameTab('documentation', 'Access Policy');
    await saveLayout('created');

    expect(
      savedPage(store, PageType.Domain)?.tabs?.find(
        (tab) => tab.id === 'documentation'
      )?.displayName
    ).toBe('Access Policy');

    await switchToPersonaUser();
    await openAsPersonaUser(DOMAIN_URL, serveDomain);

    for (const name of ['Access Policy', 'Sub Domains', 'Data Products']) {
      await expect.element(page.getByRole('tab', { name })).toBeVisible();
    }
  });

  test('a renamed Data Product tab shows its new name, the others their own', async () => {
    const store = await openEditor(byLabel('Data Product'));
    await renameTab('documentation', 'Product Details');
    await saveLayout('created');

    expect(
      savedPage(store, PageType.DataProduct)?.tabs?.find(
        (tab) => tab.id === 'documentation'
      )?.displayName
    ).toBe('Product Details');

    await switchToPersonaUser();
    await byLabel('Data Product').open();

    for (const name of [
      'Product Details',
      'Assets',
      'Activity Feeds & Tasks',
    ]) {
      await expect.element(page.getByRole('tab', { name })).toBeVisible();
    }
  });

  test('a Glossary Term page opens on the tab moved first', async () => {
    const store = await openEditor(byLabel('Glossary Term'));
    await userEvent.dragAndDrop(
      editorTab('overview'),
      editorTab('custom_properties')
    );

    await expect.element(page.getByTestId('save-button')).toBeEnabled();

    await saveLayout('created');
    const order = savedPage(store, PageType.GlossaryTerm)?.tabs?.map(
      (tab) => tab.id
    );

    expect(order?.[0]).toBe('glossary_terms');
    expect(order?.indexOf('overview')).toBeGreaterThan(
      order?.indexOf('custom_properties') ?? 0
    );

    await switchToPersonaUser();
    await openAsPersonaUser(`/glossary/${TERM_FQN}`, serveGlossary);
    const placeholder = page.getByTestId(
      'create-error-placeholder-Glossary Term'
    );

    await expect.element(placeholder).toBeVisible();

    await userEvent.click(page.getByRole('tab', { name: 'Overview' }));

    await expect
      .element(page.getByTestId('asset-description-container'))
      .toBeVisible();

    await userEvent.click(page.getByRole('tab', { name: 'Glossary Terms' }));

    await expect.element(placeholder).toBeVisible();
  });

  test('the Knowledge Graph tab appears when the RDF config answers after the editor mounted', async () => {
    // Hold `/system/config/rdf` until the editor is up: the editor computes
    // its tabs while RDF still reads as disabled.
    let release = () => undefined as void;
    const released = new Promise<void>((resolve) => {
      release = resolve;
    });
    const rdfRequests: string[] = [];
    worker.use(
      http.get('/api/v1/system/config/rdf', async ({ request }) => {
        rdfRequests.push(request.url);
        await released;

        return HttpResponse.json({ basePath: '/', rdfEnabled: true });
      })
    );
    await openEditor(byLabel('Table'), {
      wrap: (app) => (
        <>
          <ApplicationConfig />
          {app}
        </>
      ),
    });

    expect(rdfRequests).toHaveLength(1);
    expect(tabIds()).not.toContain('knowledge_graph');

    release();

    await expect.element(editorTab('knowledge_graph')).toBeVisible();
  });
});
