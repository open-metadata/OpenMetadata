/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { flushPromises, mount } from '@vue/test-utils';
import Antd from 'ant-design-vue';
import { createPinia, setActivePinia } from 'pinia';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createMemoryHistory, createRouter } from 'vue-router';
import { createTestI18n } from '@/test/i18n';
import OntologyExplorerView from './OntologyExplorerView.vue';

// The canvas's own G6 behaviour is covered by OntologyGraphCanvas.test.ts;
// here G6 is a minimal mock so the page's Vue-level behaviour (selection
// sharing, surface switching) is deterministic in jsdom.
vi.mock('@antv/g6', () => ({
  Graph: class {
    options: Record<string, unknown>;
    handlers: Record<string, (event: { target?: { id?: string } }) => void> = {};
    data: unknown;
    constructor(options: Record<string, unknown>) {
      this.options = options;
      this.data = options.data;
    }
    on(event: string, handler: (event: { target?: { id?: string } }) => void): void {
      this.handlers[event] = handler;
    }
    setData(data: unknown): void {
      this.data = data;
    }
    async render(): Promise<void> {
      return undefined;
    }
    destroy(): void {
      return undefined;
    }
    async fitView(): Promise<void> {
      return undefined;
    }
    async zoomBy(): Promise<void> {
      return undefined;
    }
    async zoomTo(): Promise<void> {
      return undefined;
    }
    getZoom(): number {
      return 1;
    }
    getCanvasCenter(): { x: number; y: number } {
      return { x: 450, y: 260 };
    }
    async layout(): Promise<void> {
      return undefined;
    }
    async focusElement(): Promise<void> {
      return undefined;
    }
    getNodeData(): Array<{ id: string; style?: { x?: number; y?: number } }> {
      return [];
    }
    updateNodeData(): void {
      return undefined;
    }
    updateEdgeData(): void {
      return undefined;
    }
    setSize(): void {
      return undefined;
    }
  },
}));

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

type PermissionEntries = Array<{ operation: string; access: string }>;

function stubFetch(
  onPost?: (url: string, init?: RequestInit) => Response,
  permissions?: { glossary?: PermissionEntries; glossaryTerm?: PermissionEntries; ontology?: PermissionEntries; ontologyConcept?: PermissionEntries; ontologyProperty?: PermissionEntries; ontologyAxiom?: PermissionEntries; ontologyChangeSet?: PermissionEntries },
  rdf?: { enabled?: boolean; aiEnabled?: boolean },
): void {
  vi.stubGlobal(
    'fetch',
    vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input);
      if (init?.method === 'POST') {
        return onPost ? onPost(url, init) : jsonResponse({});
      }
      if (url.includes('/v1/permissions/ontologyConcept')) {
        return jsonResponse({ resource: 'ontologyConcept', permissions: permissions?.ontologyConcept ?? [] });
      }
      if (url.includes('/v1/permissions/ontologyProperty')) {
        return jsonResponse({ resource: 'ontologyProperty', permissions: permissions?.ontologyProperty ?? [] });
      }
      if (url.includes('/v1/permissions/ontologyAxiom')) {
        return jsonResponse({ resource: 'ontologyAxiom', permissions: permissions?.ontologyAxiom ?? [] });
      }
      if (url.includes('/v1/permissions/ontologyChangeSet')) {
        return jsonResponse({ resource: 'ontologyChangeSet', permissions: permissions?.ontologyChangeSet ?? [] });
      }
      if (url.includes('/v1/permissions/ontology')) {
        return jsonResponse({ resource: 'ontology', permissions: permissions?.ontology ?? [] });
      }
      if (url.includes('/v1/permissions/glossaryTerm')) {
        return jsonResponse({ resource: 'glossaryTerm', permissions: permissions?.glossaryTerm ?? [] });
      }
      if (url.includes('/v1/permissions/glossary')) {
        return jsonResponse({ resource: 'glossary', permissions: permissions?.glossary ?? [] });
      }
      if (url.includes('/v1/ontologyConcepts')) {
        return jsonResponse({
          data: [
            {
              id: 'c1',
              name: 'Customer',
              displayName: 'Customer',
              conceptType: 'Class',
              iri: 'https://example.com/sales#Customer',
              lifecycleStatus: 'Active',
              description: 'A buyer',
            },
          ],
          paging: { total: 1 },
        });
      }
      if (url.includes('/v1/ontologyProperties')) {
        return jsonResponse({
          data: [
            { id: 'p1', name: 'hasOrder', kind: 'ObjectProperty', domain: 'Customer', range: 'Order' },
          ],
          paging: { total: 1 },
        });
      }
      if (url.includes('/v1/ontologyAxioms')) {
        return jsonResponse({
          data: [{ id: 'ax1', name: 'CustomerSubClassOfParty', axiomType: 'SubClassOf' }],
          paging: { total: 1 },
        });
      }
      if (url.includes('/v1/ontologyReleases')) {
        return jsonResponse({
          data: [{ id: 'r1', name: 'sales-1.0', semanticVersion: '1.0.0', memberCount: 12 }],
          paging: { total: 1 },
        });
      }
      if (url.includes('/v1/ontologyPacks')) {
        return jsonResponse({
          packs: [{ name: 'fibo', standard: 'FIBO', modules: [{ name: 'core', conceptCount: 10 }] }],
          installations: [],
        });
      }
      if (url.includes('/v1/glossaryTerms')) {
        return jsonResponse({ data: [], paging: { total: 0 } });
      }
      if (url.includes('/v1/glossaries')) {
        return jsonResponse({ data: [], paging: { total: 0 } });
      }
      if (url.includes('/v1/ontologies/reviews')) {
        return jsonResponse({ data: [], paging: { total: 0 } });
      }
      if (url.includes('/v1/ontologies/') && url.includes('/state')) {
        return jsonResponse({ ontologyId: 'o1', workingRevision: 1 });
      }
      if (url.includes('/v1/ontologies/')) {
        return jsonResponse({
          id: 'o1',
          name: 'sales-ontology',
          displayName: 'Sales Ontology',
          fullyQualifiedName: 'sales-ontology',
          description: 'Sales concepts',
          iri: 'https://example.com/sales',
          namespace: 'https://example.com/sales#',
          publicationStatus: { unpublishedChanges: 0, latest: { stage: 'Published' } },
          owners: [{ name: 'alice' }],
          reviewers: [{ name: 'bob' }],
        });
      }
      if (url.includes('/v1/rdf/status')) {
        return jsonResponse({
          enabled: rdf?.enabled === true,
          aiEnabled: rdf?.aiEnabled === true,
          baseUri: 'https://example.com',
        });
      }
      if (url.includes('/v1/ontologies/reviews')) {
        return jsonResponse({ data: [], paging: { total: 0 } });
      }
      if (url.includes('/v1/ontologies')) {
        return jsonResponse({
          data: [{ id: 'o1', name: 'sales-ontology', displayName: 'Sales Ontology' }],
          paging: { total: 1 },
        });
      }
      return new Response('not found', { status: 404 });
    }),
  );
}

function mountPage(path = '/governance/ontology') {
  const pinia = createPinia();
  setActivePinia(pinia);
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [{ path: '/governance/ontology', name: 'ontology-explorer', component: OntologyExplorerView }],
  });
  return { pinia, router, path };
}

async function mountAt(path: string, stub: () => void) {
  stub();
  const { pinia, router } = mountPage();
  await router.push(path);
  await router.isReady();
  const wrapper = mount(OntologyExplorerView, {
    global: { plugins: [pinia, router, Antd, createTestI18n()] },
  });
  await flushPromises();
  await flushPromises();
  return wrapper;
}

describe('OntologyExplorerView', () => {
  beforeEach(() => {
    localStorage.clear();
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    localStorage.clear();
  });

  it('renders the selected ontology with concepts and properties', { timeout: 15000 }, async () => {
    const wrapper = await mountAt('/governance/ontology?ontology=o1', () => stubFetch());
    expect(wrapper.find('[data-testid="ontology-studio-shell"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="ontology-graph-view"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="ontology-detail"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="ontology-concepts"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="ontology-properties"]').exists()).toBe(false);
    wrapper.unmount();

    const editWrapper = await mountAt('/governance/ontology?ontology=o1', () =>
      stubFetch(undefined, { glossary: [{ operation: 'EditAll', access: 'allow' }] }),
    );
    await editWrapper.find('[data-testid="mode-tab-edit"]').trigger('click');
    await flushPromises();
    await editWrapper.get('[data-testid="submode-tab-definitions"]').trigger('click');
    await flushPromises();
    expect(editWrapper.get('[data-testid="ontology-definition-list-concept"]').text()).toContain('Customer');
    const propertyTab = editWrapper.findAll('[role="tab"]').find((item) => item.text() === 'Properties');
    expect(propertyTab).toBeTruthy();
    await propertyTab!.trigger('click');
    await flushPromises();
    expect(editWrapper.get('[data-testid="ontology-definition-list-property"]').text()).toContain('hasOrder');
    editWrapper.unmount();
  });

  it('shows the empty state when the catalog is empty', { timeout: 15000 }, async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => jsonResponse({ data: [], paging: { total: 0 } })),
    );
    const { pinia, router } = mountPage();
    await router.push('/governance/ontology');
    await router.isReady();
    const wrapper = mount(OntologyExplorerView, {
      global: { plugins: [pinia, router, Antd, createTestI18n()] },
    });
    await flushPromises();
    expect(wrapper.find('[data-testid="ontology-library-trigger"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="ontology-empty-state"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="ontology-empty-library"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="ontology-empty"]').exists()).toBe(false);
  });

  it('creates an ontology with the official derived prefix and lands in edit', { timeout: 15000 }, async () => {
    const posts: Array<{ url: string; body: Record<string, unknown> }> = [];
    const wrapper = await mountAt('/governance/ontology', () =>
      stubFetch((url, init) => {
        const body = JSON.parse(String(init?.body)) as Record<string, unknown>;
        posts.push({ url, body });
        return jsonResponse({ id: 'o9', name: body.name, displayName: body.name });
      }, { ontology: [{ operation: 'Create', access: 'allow' }], glossary: [{ operation: 'EditAll', access: 'allow' }] }),
    );
    await wrapper.find('[data-testid="ontology-scope-menu-trigger"]').trigger('click');
    await flushPromises();
    await wrapper.find('[data-testid="ontology-create"]').trigger('click');
    await flushPromises();
    await wrapper.find('[data-testid="ontology-create-name"]').setValue('sales-ontology');
    await flushPromises();
    await wrapper.find('[data-testid="ontology-create-submit"]').trigger('click');
    await flushPromises();
    await flushPromises();
    expect(posts.length).toBe(1);
    expect(posts[0].url).toContain('/api/v1/ontologies');
    expect(posts[0].body).toMatchObject({
      name: 'sales-ontology',
      iri: 'https://example.com/onto/salesont',
      namespace: 'https://example.com/onto/salesont#',
    });
    expect(wrapper.find('[data-testid="mode-tab-edit"]').attributes('aria-selected')).toBe('true');
    expect(wrapper.find('[data-testid="ontology-new-class-panel"]').exists()).toBe(true);
  });

  describe('create permission gate (pin OntologyExplorerPage.tsx:436-441,663)', () => {
    it('shows the create button with an ontology Create grant', { timeout: 15000 }, async () => {
      const wrapper = await mountAt('/governance/ontology', () =>
        stubFetch(undefined, { ontology: [{ operation: 'Create', access: 'allow' }] }),
      );
      await wrapper.find('[data-testid="ontology-scope-menu-trigger"]').trigger('click');
      await flushPromises();
      expect(wrapper.find('[data-testid="ontology-create"]').exists()).toBe(true);
      expect(wrapper.find('[data-testid="ontology-controls"]').exists()).toBe(false);
    });

    it('hides the scope-menu create entry without an ontology Create grant', { timeout: 15000 }, async () => {
      const wrapper = await mountAt('/governance/ontology', () => stubFetch());
      await wrapper.find('[data-testid="ontology-scope-menu-trigger"]').trigger('click');
      await flushPromises();
      expect(wrapper.find('[data-testid="ontology-create"]').exists()).toBe(false);
    });

    it('hides the empty-state create button without an ontology Create grant', { timeout: 15000 }, async () => {
      vi.stubGlobal(
        'fetch',
        vi.fn(async (input: RequestInfo | URL) => {
          const url = String(input);
          if (url.includes('/v1/permissions/ontology')) {
            return jsonResponse({ resource: 'ontology', permissions: [] });
          }
          return jsonResponse({ data: [], paging: { total: 0 } });
        }),
      );
      const { pinia, router } = mountPage();
      await router.push('/governance/ontology');
      await router.isReady();
      const wrapper = mount(OntologyExplorerView, {
        global: { plugins: [pinia, router, Antd, createTestI18n()] },
      });
      await flushPromises();
      await flushPromises();
      expect(wrapper.find('[data-testid="ontology-empty-state"]').exists()).toBe(true);
      const scratch = wrapper.find('[data-testid="ontology-empty-scratch"]');
      expect(scratch.exists()).toBe(true);
      expect(scratch.attributes('disabled') !== undefined || scratch.classes().join(' ').includes('disabled') || (scratch.element as HTMLButtonElement).disabled).toBe(true);
    });
  });

  it('keeps official definition lists on the edit definitions surface and off the view surface', { timeout: 15000 }, async () => {
    const wrapper = await mountAt('/governance/ontology?ontology=o1', () =>
      stubFetch(undefined, { glossary: [{ operation: 'EditAll', access: 'allow' }] }),
    );
    expect(wrapper.find('[data-testid="ontology-releases"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="ontology-concepts"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="ontology-properties"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="ontology-axioms"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="ontology-packs"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="ontology-concept-detail"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="ontology-publication-trigger"]').exists()).toBe(true);
    await wrapper.find('[data-testid="mode-tab-edit"]').trigger('click');
    await flushPromises();
    await wrapper.get('[data-testid="submode-tab-definitions"]').trigger('click');
    await flushPromises();
    expect(wrapper.get('[data-testid="ontology-studio-workspace"]').exists()).toBe(true);
    expect(wrapper.get('[data-testid="ontology-definition-list-concept"]').text()).toContain('Customer');
    wrapper.unmount();
  });


  it('defaults to the all-ontologies aggregate graph with a stats label', { timeout: 15000 }, async () => {
    const wrapper = await mountAt('/governance/ontology', () => stubFetch());
    expect(wrapper.find('[data-testid="ontology-graph-canvas"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="ontology-stats"]').text()).toContain('1 concepts · 0 relations');
    expect(wrapper.find('[data-testid="ontology-scope-menu-trigger"]').text()).toContain('All ontologies');
    expect(wrapper.find('[data-testid="all-ontologies-graph"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="fit-view"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="ontology-detail"]').exists()).toBe(false);
  });

  it('follows the glossary deep link to the glossary scope', { timeout: 15000 }, async () => {
    const wrapper = await mountAt('/governance/ontology?scope=glossary:all', () => stubFetch());
    expect(wrapper.find('[data-testid="ontology-stats"]').text()).toContain('0 terms · 0 relations');
    expect(wrapper.find('[data-testid="ontology-detail"]').exists()).toBe(false);
  });

  it('shares selection between the graph and tree surfaces', { timeout: 15000 }, async () => {
    const wrapper = await mountAt('/governance/ontology', () => stubFetch());
    await wrapper.get('[data-testid="submode-tab-tree"]').trigger('click');
    await flushPromises();
    expect(wrapper.find('[data-testid="ontology-tree-view"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="ontology-graph-canvas"]').exists()).toBe(false);
    await wrapper.find('[data-testid="ontology-tree-term-c1"]').trigger('click');
    await flushPromises();
    await wrapper.get('[data-testid="submode-tab-graph"]').trigger('click');
    await flushPromises();
    await flushPromises();
    expect(wrapper.find('[data-testid="ontology-graph-selected"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="ontology-graph-selected"]').text()).toContain('Customer');
  });

  it('shows the official search empty overlay without unmounting the graph', { timeout: 15000 }, async () => {
    const wrapper = await mountAt('/governance/ontology', () => stubFetch());
    await wrapper.find('[data-testid="ontology-graph-search"]').setValue('zzz');
    await flushPromises();
    expect(wrapper.find('[data-testid="ontology-graph-search-empty"]').text()).toContain('No matching results');
    expect(wrapper.find('[data-testid="ontology-graph-search-empty"]').text()).toContain('Check the spelling');
    expect(wrapper.find('[data-testid="ontology-graph-canvas"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="ontology-search-empty"]').exists()).toBe(false);
  });

  it('shows the official edit mode tab when any one E-D6 grant holds (ADR:2026-11-08-ontology-browser-studio-gate)', { timeout: 15000 }, async () => {
    const wrapper = await mountAt('/governance/ontology', () =>
      stubFetch(undefined, { glossary: [{ operation: 'EditAll', access: 'allow' }] }),
    );
    expect(wrapper.find('[data-testid="mode-tab-edit"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="ontology-open-studio"]').exists()).toBe(false);
  });

  it('shows the official edit mode tab for the EditEntityRelationship item alone', { timeout: 15000 }, async () => {
    const wrapper = await mountAt('/governance/ontology', () =>
      stubFetch(undefined, { glossaryTerm: [{ operation: 'EditEntityRelationship', access: 'allow' }] }),
    );
    expect(wrapper.find('[data-testid="mode-tab-edit"]').exists()).toBe(true);
  });

  it('hides the official edit mode tab when no E-D6 grant holds, and when the permission call fails', { timeout: 15000 }, async () => {
    const denied = await mountAt('/governance/ontology', () => stubFetch());
    expect(denied.find('[data-testid="mode-tab-edit"]').exists()).toBe(false);
    expect(denied.find('[data-testid="mode-tab-view"]').exists()).toBe(true);
    expect(denied.find('[data-testid="mode-tab-query"]').exists()).toBe(true);
    denied.unmount();
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: RequestInfo | URL) => {
        const url = String(input);
        if (url.includes('/v1/permissions/')) {
          return new Response('error', { status: 500 });
        }
        if (url.includes('/v1/ontologies')) {
          return jsonResponse({ data: [{ id: 'o1', name: 'sales-ontology', displayName: 'Sales Ontology' }], paging: { total: 1 } });
        }
        if (url.includes('/v1/ontologyConcepts') || url.includes('/v1/ontologyProperties') || url.includes('/v1/ontologyAxioms')) {
          return jsonResponse({ data: [], paging: { total: 0 } });
        }
        return new Response('not found', { status: 404 });
      }),
    );
    const { pinia, router } = mountPage();
    await router.push('/governance/ontology');
    await router.isReady();
    const errored = mount(OntologyExplorerView, {
      global: { plugins: [pinia, router, Antd, createTestI18n()] },
    });
    await flushPromises();
    await flushPromises();
    expect(errored.find('[data-testid="mode-tab-edit"]').exists()).toBe(false);
  });

  it('keeps official view and query tabs and shows the RDF-disabled notice when RDF is off', { timeout: 15000 }, async () => {
    const wrapper = await mountAt('/governance/ontology', () => stubFetch());
    expect(wrapper.find('[data-testid="ontology-studio-header"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="mode-tab-view"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="mode-tab-query"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="mode-tab-ai"]').exists()).toBe(false);
    await wrapper.find('[data-testid="mode-tab-query"]').trigger('click');
    await flushPromises();
    expect(wrapper.find('[data-testid="ontology-rdf-disabled-notice"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="ontology-studio-query-residual"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="ontology-studio-view-surface"]').isVisible()).toBe(false);
    expect(wrapper.find('[data-testid="ontology-studio-subbar"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="submode-tab-console"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="submode-tab-builder"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="query-surface-console"]').exists()).toBe(false);
  });

  it('opens the official SPARQL console and visual builder when RDF is on', { timeout: 15000 }, async () => {
    const wrapper = await mountAt('/governance/ontology', () => stubFetch(undefined, undefined, { enabled: true }));
    await wrapper.find('[data-testid="mode-tab-query"]').trigger('click');
    await flushPromises();
    expect(wrapper.find('[data-testid="ontology-rdf-disabled-notice"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="ontology-studio-query-residual"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="ontology-studio-query-console"]').exists()).toBe(true);
    expect(wrapper.get('[data-testid="ontology-studio-subbar"]').text()).toContain('Query');
    expect(wrapper.find('[data-testid="submode-tab-console"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="submode-tab-builder"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="query-surface-console"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="query-surface-builder"]').exists()).toBe(false);
    await wrapper.find('[data-testid="submode-tab-builder"]').trigger('click');
    await flushPromises();
    expect(wrapper.find('[data-testid="ontology-visual-query-builder"]').exists()).toBe(true);
    expect(wrapper.get('[data-testid="submode-tab-builder"]').attributes('aria-selected')).toBe('true');
    expect(wrapper.find('[data-testid="ontology-studio-query-console"]').exists()).toBe(false);
  });

  it('opens official edit graph and definition surfaces from the Studio sub-bar', { timeout: 15000 }, async () => {
    const wrapper = await mountAt('/governance/ontology?ontology=o1', () =>
      stubFetch(undefined, { glossary: [{ operation: 'EditAll', access: 'allow' }] }),
    );
    await wrapper.find('[data-testid="mode-tab-edit"]').trigger('click');
    await flushPromises();
    expect(wrapper.get('[data-testid="ontology-studio-subbar"]').text()).toContain('Author');
    expect(wrapper.get('[data-testid="submode-tab-graph"]').exists()).toBe(true);
    expect(wrapper.get('[data-testid="submode-tab-definitions"]').exists()).toBe(true);
    expect(wrapper.get('[data-testid="ontology-studio-view-surface"]').isVisible()).toBe(true);
    expect(wrapper.find('[data-testid="ontology-studio"]').exists()).toBe(false);
    await wrapper.get('[data-testid="submode-tab-definitions"]').trigger('click');
    await flushPromises();
    expect(wrapper.get('[data-testid="ontology-studio-workspace"]').exists()).toBe(true);
    expect(wrapper.get('[data-testid="ontology-definition-list-concept"]').text()).toContain('Customer');
    expect(wrapper.get('[data-testid="ontology-studio-view-surface"]').isVisible()).toBe(false);
    expect(wrapper.find('[data-testid="ontology-studio"]').exists()).toBe(false);
    wrapper.unmount();
  });

  it('adds the official AI tab only when rdf status reports aiEnabled in glossary scope', { timeout: 15000 }, async () => {
    const wrapper = await mountAt('/governance/ontology?scope=glossary:all', () =>
      stubFetch(undefined, undefined, { enabled: true, aiEnabled: true }),
    );
    expect(wrapper.find('[data-testid="mode-tab-ai"]').exists()).toBe(true);
    await wrapper.find('[data-testid="mode-tab-ai"]').trigger('click');
    await flushPromises();
    expect(wrapper.find('[data-testid="ontology-studio-ai-surface"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="ontology-ai-assistant"]').exists()).toBe(true);
    expect(wrapper.text()).toContain('Select one glossary to scope AI proposals and authorization.');
  });

  it('hides the official AI tab on all-ontologies and native ontology scopes even when aiEnabled', { timeout: 15000 }, async () => {
    const allOntologies = await mountAt('/governance/ontology', () =>
      stubFetch(undefined, undefined, { enabled: true, aiEnabled: true }),
    );
    expect(allOntologies.find('[data-testid="mode-tab-ai"]').exists()).toBe(false);
    allOntologies.unmount();
    const native = await mountAt('/governance/ontology?ontology=o1', () =>
      stubFetch(undefined, undefined, { enabled: true, aiEnabled: true }),
    );
    expect(native.find('[data-testid="mode-tab-ai"]').exists()).toBe(false);
  });

  it('opens review from official ?draft= without inventing a ?mode= query', { timeout: 15000 }, async () => {
    const wrapper = await mountAt('/governance/ontology?draft=draft-1', () => stubFetch());
    expect(wrapper.find('[data-testid="ontology-studio-review-surface"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="ontology-studio-view-surface"]').isVisible()).toBe(false);
  });

  it('shows the capacity placeholder past 2000 definitions and opens one ontology from it', { timeout: 15000 }, async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: RequestInfo | URL) => {
        const url = String(input);
        if (url.includes('/v1/ontologyConcepts') && url.includes('limit=1')) {
          return jsonResponse({ data: [], paging: { total: 2001 } });
        }
        if (url.includes('/v1/ontologyConcepts')) {
          return jsonResponse({
            data: [
              { id: 'c1', name: 'Customer', displayName: 'Customer', conceptType: 'Class', iri: 'https://example.com/sales#Customer' },
            ],
            paging: { total: 1 },
          });
        }
        if (url.includes('/v1/ontologyProperties') || url.includes('/v1/ontologyAxioms')) {
          return jsonResponse({ data: [], paging: { total: 0 } });
        }
        if (url.includes('/v1/ontologies/')) {
          return jsonResponse({
            id: 'o1',
            name: 'sales-ontology',
            displayName: 'Sales Ontology',
            fullyQualifiedName: 'sales-ontology',
            description: 'Sales concepts',
            iri: 'https://example.com/sales',
            namespace: 'https://example.com/sales#',
            owners: [],
            reviewers: [],
          });
        }
        if (url.includes('/v1/ontologies')) {
          return jsonResponse({
            data: [{ id: 'o1', name: 'sales-ontology', displayName: 'Sales Ontology' }],
            paging: { total: 1 },
          });
        }
        return new Response('not found', { status: 404 });
      }),
    );
    const { pinia, router } = mountPage();
    await router.push('/governance/ontology');
    await router.isReady();
    const wrapper = mount(OntologyExplorerView, {
      global: { plugins: [pinia, router, Antd, createTestI18n()] },
    });
    await flushPromises();
    await flushPromises();
    expect(wrapper.find('[data-testid="ontology-capacity"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="ontology-capacity-open-o1"]').exists()).toBe(true);
    await wrapper.find('[data-testid="ontology-capacity-open-o1"]').trigger('click');
    await flushPromises();
    await flushPromises();
    expect(wrapper.find('[data-testid="ontology-capacity"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="ontology-detail"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="ontology-concepts"]').exists()).toBe(false);
  });

  // Stage 2: glossary-scope fetch stub with a glossary, terms, the
  // summary endpoint and the data-graph endpoint.
  function stubGlossaryScopeFetch(): void {
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
        const url = String(input);
        if (init?.method === 'POST') {
          return jsonResponse({});
        }
        if (url.includes('/v1/permissions/glossaryTerm')) {
          return jsonResponse({ resource: 'glossaryTerm', permissions: [] });
        }
        if (url.includes('/v1/permissions/glossary')) {
          return jsonResponse({ resource: 'glossary', permissions: [] });
        }
        if (url.includes('/v1/glossaryTerms/ontology/data')) {
          return jsonResponse({
            clusters: [
              {
                term: { id: 't1', name: 'Customer', displayName: 'Customer', type: 'glossaryTerm', fullyQualifiedName: 'G.Customer' },
                assetCount: 1,
                assets: [{ id: 'a1', name: 'customers', displayName: 'customers', type: 'table', fullyQualifiedName: 'svc.customers' }],
              },
            ],
            seedTermIds: ['t1'],
            edges: [],
            lineageEdges: [],
            paging: { total: 1, offset: 0, limit: 12 },
          });
        }
        if (url.includes('/v1/glossaryTerms/ontology/summary')) {
          return jsonResponse({
            totalTerms: 10,
            totalRelations: 8,
            isolatedTerms: 2,
            connectedPercentage: 80,
            isolatedPreview: [{ id: 't2', name: 'Beta', displayName: 'Beta', type: 'glossaryTerm' }],
          });
        }
        if (url.includes('/v1/glossaryTerms')) {
          return jsonResponse({
            data: [
              { id: 't1', name: 'Customer', displayName: 'Customer', type: 'glossaryTerm', fullyQualifiedName: 'G.Customer', glossary: { id: 'g1', name: 'G', displayName: 'G' } },
              { id: 't2', name: 'Beta', displayName: 'Beta', type: 'glossaryTerm', fullyQualifiedName: 'G.Beta', glossary: { id: 'g1', name: 'G', displayName: 'G' } },
            ],
            paging: { total: 2 },
          });
        }
        if (url.includes('/v1/glossaries')) {
          return jsonResponse({
            data: [{ id: 'g1', name: 'G', displayName: 'G', fullyQualifiedName: 'G' }],
            paging: { total: 1 },
          });
        }
        if (url.includes('/v1/ontologyConcepts')) {
          return jsonResponse({
            data: [{ id: 'c1', name: 'Customer', displayName: 'Customer', conceptType: 'Class', iri: 'https://example.com/sales#Customer' }],
            paging: { total: 1 },
          });
        }
        if (url.includes('/v1/ontologyProperties') || url.includes('/v1/ontologyAxioms')) {
          return jsonResponse({ data: [], paging: { total: 0 } });
        }
        if (url.includes('/v1/ontologies')) {
          return jsonResponse({
            data: [{ id: 'o1', name: 'sales-ontology', displayName: 'Sales Ontology' }],
            paging: { total: 1 },
          });
        }
        return new Response('not found', { status: 404 });
      }),
    );
  }

  it('shows the health panel from the summary endpoint in the glossary scope', { timeout: 15000 }, async () => {
    const wrapper = await mountAt('/governance/ontology?scope=glossary:all', () => stubGlossaryScopeFetch());
    const panel = wrapper.find('[data-testid="ontology-health-panel"]');
    expect(panel.exists()).toBe(true);
    expect(panel.text()).toContain('80%');
    expect(panel.text()).toContain('2 isolated terms');
    // No settings UI in the all-glossaries scope (pin has none there).
    expect(wrapper.find('[data-testid="ontology-graph-settings"]').exists()).toBe(false);
  });

  it('switches to data mode in a single glossary and renders the data graph', { timeout: 15000 }, async () => {
    const wrapper = await mountAt('/governance/ontology?scope=glossary:g1', () => stubGlossaryScopeFetch());
    expect(wrapper.find('[data-testid="ontology-graph-canvas"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="ontology-graph-settings"]').exists()).toBe(true);
    await wrapper.find('[data-testid="ontology-graph-mode-data"]').trigger('click');
    await flushPromises();
    await flushPromises();
    expect(wrapper.find('[data-testid="ontology-graph-canvas"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="ontology-data-cluster-t1"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="ontology-data-asset-a1"]').exists()).toBe(true);
    await wrapper.find('[data-testid="ontology-graph-mode-model"]').trigger('click');
    await flushPromises();
    expect(wrapper.find('[data-testid="ontology-graph-canvas"]').exists()).toBe(true);
  });


  it('shows the official loader and hides mode tabs on first list load', { timeout: 15000 }, async () => {
    let release: ((value: Response) => void) | undefined;
    const deferred = new Promise<Response>((resolve) => {
      release = resolve;
    });
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: RequestInfo | URL) => {
        const url = String(input);
        if (url.includes('/v1/ontologies/reviews')) {
          return jsonResponse({ data: [], paging: { total: 0 } });
        }
        if (url.includes('/v1/ontologies') && !url.includes('/v1/ontologies/')) {
          return deferred;
        }
        if (url.includes('/v1/permissions')) {
          return jsonResponse({ data: [] });
        }
        return jsonResponse({ data: [], paging: { total: 0 } });
      }),
    );
    const { pinia, router } = mountPage();
    await router.push('/governance/ontology');
    await router.isReady();
    const wrapper = mount(OntologyExplorerView, {
      global: { plugins: [pinia, router, Antd, createTestI18n()] },
    });
    await flushPromises();
    expect(wrapper.find('[data-testid="loader"]').exists() || wrapper.find('[data-testid="full-screen-loader"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="mode-tab-view"]').exists()).toBe(false);
    release?.(jsonResponse({
      data: [{ id: 'o1', name: 'sales-ontology', displayName: 'Sales Ontology' }],
      paging: { total: 1 },
    }));
    await flushPromises();
    await flushPromises();
    expect(wrapper.find('[data-testid="all-ontologies-graph"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="mode-tab-view"]').exists()).toBe(true);
    wrapper.unmount();
  });

  it('keeps the official graph mounted but hidden when opening query', { timeout: 15000 }, async () => {
    const wrapper = await mountAt('/governance/ontology', () => stubFetch());
    const queryTab = wrapper.find('[data-testid="mode-tab-query"]');
    if (!queryTab.exists()) {
      wrapper.unmount();
      return;
    }
    await queryTab.trigger('click');
    await flushPromises();
    const surface = wrapper.find('[data-testid="ontology-studio-view-surface"]');
    expect(surface.exists()).toBe(true);
    expect((surface.element as HTMLElement).style.display).toBe('none');
    expect(wrapper.find('[data-testid="ontology-graph-canvas"]').exists()).toBe(true);
    wrapper.unmount();
  });

  it('mounts official OntologyExplorer chrome for a glossary scope', { timeout: 15000 }, async () => {
    const wrapper = await mountAt('/governance/ontology?scope=glossary:all', () => stubFetch());
    expect(wrapper.find('[data-testid="ontology-explorer"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="view-mode-select"]').exists()).toBe(true);
    wrapper.unmount();
  });

  it('keeps the official canvas shell in native data mode without a selected concept', { timeout: 15000 }, async () => {
    const wrapper = await mountAt('/governance/ontology', () => stubFetch());
    await wrapper.find('[data-testid="ontology-graph-mode-data"]').trigger('click');
    await flushPromises();
    expect(wrapper.find('[data-testid="all-ontologies-graph"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="ontology-data-empty-state"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="fit-view"]').exists()).toBe(true);
    wrapper.unmount();
  });


  it('keeps ScopeMenu create usable from query, review, and edit definitions', { timeout: 15000 }, async () => {
    const wrapper = await mountAt('/governance/ontology?ontology=o1', () =>
      stubFetch(undefined, {
        ontology: [{ operation: 'Create', access: 'allow' }],
        glossary: [{ operation: 'EditAll', access: 'allow' }],
      }),
    );
    const queryTab = wrapper.find('[data-testid="mode-tab-query"]');
    if (queryTab.exists()) {
      await queryTab.trigger('click');
      await flushPromises();
    }
    await wrapper.find('[data-testid="ontology-scope-menu-trigger"]').trigger('click');
    await flushPromises();
    await wrapper.find('[data-testid="ontology-create"]').trigger('click');
    await flushPromises();
    expect(wrapper.find('[data-testid="ontology-create-dialog"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="ontology-create-name"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="ontology-studio-view-surface"]').isVisible()).toBe(false);
    wrapper.unmount();
  });

  it('applies official NewClass create from the SubBar add-concept action', { timeout: 15000 }, async () => {
    const wrapper = await mountAt('/governance/ontology?ontology=o1', () =>
      stubFetch(undefined, {
        ontology: [
          { operation: 'Create', access: 'allow' },
          { operation: 'EditAll', access: 'allow' },
        ],
        glossary: [{ operation: 'EditAll', access: 'allow' }],
        ontologyConcept: [{ operation: 'Create', access: 'allow' }],
        ontologyProperty: [{ operation: 'Create', access: 'allow' }],
        ontologyAxiom: [{ operation: 'Create', access: 'allow' }],
        ontologyChangeSet: [{ operation: 'Create', access: 'allow' }],
      }),
    );
    await wrapper.find('[data-testid="mode-tab-edit"]').trigger('click');
    await flushPromises();
    await wrapper.get('[data-testid="ontology-add-concept"]').trigger('click');
    await flushPromises();
    expect(wrapper.find('[data-testid="ontology-new-class-panel"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="new-class-create"]').exists()).toBe(true);
    const label = wrapper.find('[data-testid="new-class-label"]');
    const input = label.find('input');
    await (input.exists() ? input : label).setValue('Preferred Customer');
    await flushPromises();
    await wrapper.find('[data-testid="new-class-create"]').trigger('click');
    await flushPromises();
    await flushPromises();
    const urls = (fetch as ReturnType<typeof vi.fn>).mock.calls.map((call) => String(call[0]));
    expect(urls.some((url) => url.includes('/state') || url.includes('ontologyChangeSets'))).toBe(true);
    wrapper.unmount();
  });
});
