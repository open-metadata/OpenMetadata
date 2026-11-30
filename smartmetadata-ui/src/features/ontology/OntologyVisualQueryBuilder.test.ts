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
import { describe, expect, it, vi } from 'vitest';
import { createTestI18n } from '@/test/i18n';
import OntologyVisualQueryBuilder from './OntologyVisualQueryBuilder.vue';

vi.mock('@/stores/auth', () => ({
  useAuthStore: () => ({ user: { isAdmin: true } }),
}));

const { runSparqlQuery } = vi.hoisted(() => ({
  runSparqlQuery: vi.fn(async (params: { query: string }) => ({
    format: 'json' as const,
    body: '{}',
    parsed: { head: { vars: ['concept'] }, results: { bindings: [] } },
    contentType: 'application/sparql-results+json',
    durationMs: 3,
    query: params.query,
  })),
}));

vi.mock('@/api/sparql', async () => {
  const actual = await vi.importActual<typeof import('@/api/sparql')>('@/api/sparql');
  return {
    ...actual,
    runSparqlQuery,
    runOntologySparqlQuery: vi.fn(),
    runGlossarySparqlQuery: vi.fn(),
  };
});

describe('OntologyVisualQueryBuilder', () => {
  it('renders official builder chrome and can edit the generated query as SPARQL', async () => {
    const wrapper = mount(OntologyVisualQueryBuilder, {
      global: { plugins: [Antd, createTestI18n()] },
    });
    expect(wrapper.find('[data-testid="ontology-visual-query-builder"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="ontology-builder-find-concepts"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="ontology-generated-sparql"]').text()).toContain('SELECT');
    await wrapper.find('[data-testid="ontology-builder-edit-as-sparql"]').trigger('click');
    expect(wrapper.emitted('editAsSparql')?.[0]?.[0]).toContain('PREFIX om:');
    await wrapper.find('[data-testid="ontology-builder-run"]').trigger('click');
    await flushPromises();
    expect(runSparqlQuery).toHaveBeenCalled();
  });
});
