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
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { createTestI18n } from '@/test/i18n';
import OntologyStudioQueryConsole from './OntologyStudioQueryConsole.vue';

const authState = vi.hoisted(() => ({ isAdmin: false }));
const sparqlState = vi.hoisted(() => ({
  saved: [] as Array<{ id: string; name: string; query: string; format: 'json'; inference: 'none'; savedAt: number }>,
  templates: [] as Array<{ id: string; name: string; query: string; format: 'json'; inference: 'none'; savedAt: number }>,
  runs: [] as Array<{ path: string; query: string }>,
}));

vi.mock('@/stores/auth', () => ({
  useAuthStore: () => ({
    user: { isAdmin: authState.isAdmin },
  }),
}));

vi.mock('@/api/sparql', async () => {
  const actual = await vi.importActual<typeof import('@/api/sparql')>('@/api/sparql');
  return {
    ...actual,
    getSavedSparqlQueries: vi.fn(async () => sparqlState.saved),
    getSparqlQueryTemplates: vi.fn(async () => sparqlState.templates),
    replaceSavedSparqlQueries: vi.fn(async (next) => {
      sparqlState.saved = next;
      return next;
    }),
    replaceSparqlQueryTemplates: vi.fn(async (next) => {
      sparqlState.templates = next;
      return next;
    }),
    runSparqlQuery: vi.fn(async (params) => {
      sparqlState.runs.push({ path: '/v1/rdf/sparql', query: params.query });
      return {
        format: 'json',
        body: '{"head":{"vars":["conceptFqn"]},"results":{"bindings":[{"conceptFqn":{"type":"literal","value":"Sales.Customer"}}]}}',
        parsed: {
          head: { vars: ['conceptFqn'] },
          results: { bindings: [{ conceptFqn: { type: 'literal', value: 'Sales.Customer' } }] },
        },
        contentType: 'application/sparql-results+json',
        durationMs: 12,
      };
    }),
    runOntologySparqlQuery: vi.fn(async (id, params) => {
      sparqlState.runs.push({ path: `/v1/ontologies/${id}/sparql`, query: params.query });
      return {
        format: 'json',
        body: '{"head":{"vars":["concept"]},"results":{"bindings":[]}}',
        parsed: { head: { vars: ['concept'] }, results: { bindings: [] } },
        contentType: 'application/sparql-results+json',
        durationMs: 9,
      };
    }),
    runGlossarySparqlQuery: vi.fn(async (id, params) => {
      sparqlState.runs.push({ path: `/v1/glossaries/${id}/sparql`, query: params.query });
      return {
        format: 'json',
        body: '{"head":{"vars":["conceptFqn"]},"results":{"bindings":[]}}',
        parsed: { head: { vars: ['conceptFqn'] }, results: { bindings: [] } },
        contentType: 'application/sparql-results+json',
        durationMs: 8,
      };
    }),
  };
});

function mountConsole(props: Record<string, unknown> = {}) {
  return mount(OntologyStudioQueryConsole, {
    props,
    global: { plugins: [Antd, createTestI18n()] },
  });
}

describe('OntologyStudioQueryConsole', () => {
  beforeEach(() => {
    authState.isAdmin = false;
    sparqlState.saved = [];
    sparqlState.templates = [];
    sparqlState.runs = [];
  });

  it('renders the official console chrome and empty results', async () => {
    const wrapper = mountConsole();
    await flushPromises();
    expect(wrapper.find('[data-testid="ontology-studio-query-console"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="ontology-query-sample-rail"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="ontology-sparql-editor"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="ontology-sparql-results-empty"]').exists()).toBe(true);
  });

  it('runs a native ontology query without requiring a glossary', async () => {
    const wrapper = mountConsole({ selectedOntologyId: 'o1' });
    await flushPromises();
    await wrapper.find('[data-testid="ontology-sparql-run"]').trigger('click');
    await flushPromises();
    expect(sparqlState.runs).toEqual([
      expect.objectContaining({ path: '/v1/ontologies/o1/sparql' }),
    ]);
    expect(wrapper.find('[data-testid="ontology-sparql-no-rows"]').exists()).toBe(true);
  });

  it('runs a glossary-scoped query on the official glossary SPARQL path', async () => {
    const wrapper = mountConsole({ selectedGlossaryIds: ['g1'] });
    await flushPromises();
    await wrapper.find('[data-testid="ontology-sparql-run"]').trigger('click');
    await flushPromises();
    expect(sparqlState.runs[0]?.path).toBe('/v1/glossaries/g1/sparql');
  });

  it('keeps unrestricted knowledge-graph queries admin-only', async () => {
    const denied = mountConsole();
    await flushPromises();
    await denied.find('[data-testid="ontology-sparql-run"]').trigger('click');
    await flushPromises();
    expect(denied.find('[data-testid="ontology-sparql-error"]').exists()).toBe(true);
    expect(sparqlState.runs).toHaveLength(0);
    denied.unmount();

    authState.isAdmin = true;
    const allowed = mountConsole();
    await flushPromises();
    await allowed.find('[data-testid="ontology-sparql-run"]').trigger('click');
    await flushPromises();
    expect(sparqlState.runs[0]?.path).toBe('/v1/rdf/sparql');
    expect(allowed.find('[data-testid="ontology-sparql-chips"]').exists()).toBe(true);
    allowed.unmount();
  });

  it('renders an RDF 1.2-shaped term in the results instead of crashing', async () => {
    authState.isAdmin = true;
    const wrapper = mountConsole();
    await flushPromises();
    await wrapper.find('[data-testid="ontology-sparql-run"]').trigger('click');
    await flushPromises();
    expect(wrapper.find('[data-testid="ontology-sparql-result"]').exists()).toBe(true);
    expect(wrapper.text()).toContain('Sales.Customer');
  });
});
