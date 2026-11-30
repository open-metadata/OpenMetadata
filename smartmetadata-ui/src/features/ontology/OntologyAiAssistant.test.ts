/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { flushPromises, mount } from '@vue/test-utils';
import Antd from 'ant-design-vue';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { createTestI18n } from '@/test/i18n';
import type { OntologyGraphData } from '@/features/ontology/ontologyGraph';
import OntologyAiAssistant from './OntologyAiAssistant.vue';

const {
  suggestOntologyRelationships,
  suggestOntologyMappings,
  generateOntologySparql,
  generateOntologyDomainDraft,
  createOntologyChangeSet,
} = vi.hoisted(() => ({
  suggestOntologyRelationships: vi.fn(),
  suggestOntologyMappings: vi.fn(),
  generateOntologySparql: vi.fn(),
  generateOntologyDomainDraft: vi.fn(),
  createOntologyChangeSet: vi.fn(),
}));

vi.mock('@/api/ontologyEdit', () => ({
  suggestOntologyRelationships,
  suggestOntologyMappings,
  generateOntologySparql,
  generateOntologyDomainDraft,
  createOntologyChangeSet,
}));

const glossary = { id: 'g1', name: 'sales', fullyQualifiedName: 'Sales.Glossary', displayName: 'Sales' };
const graph: OntologyGraphData = {
  nodes: [
    { id: 't1', label: 'Isolated', type: 'glossaryTerm', glossaryId: 'g1' },
    { id: 't2', label: 'Connected', type: 'glossaryTerm', glossaryId: 'g1' },
    { id: 't3', label: 'Other', type: 'glossaryTerm', glossaryId: 'g1' },
  ],
  edges: [{ id: 'e1', source: 't2', target: 't3', relationType: 'relatedTo', edgeKind: 'ontology' }],
};

function render(props?: Record<string, unknown>) {
  return mount(OntologyAiAssistant, {
    props: {
      canCreateDraft: true,
      glossary,
      graphData: graph,
      relationshipTypes: [{ id: 'rt1', name: 'relatedTo' }],
      ...props,
    },
    global: { plugins: [Antd, createTestI18n()] },
  });
}

describe('OntologyAiAssistant', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('renders no workflows until one glossary is explicitly selected', () => {
    const wrapper = render({ glossary: undefined });
    expect(wrapper.text()).toContain('Select one glossary to scope AI proposals and authorization.');
    expect(suggestOntologyRelationships).not.toHaveBeenCalled();
    expect(suggestOntologyMappings).not.toHaveBeenCalled();
    expect(generateOntologySparql).not.toHaveBeenCalled();
    expect(generateOntologyDomainDraft).not.toHaveBeenCalled();
  });

  it('keeps Draft-only authoring controls hidden for a read-only user', () => {
    const wrapper = render({ canCreateDraft: false });
    expect(wrapper.find('[data-testid="ontology-ai-tab-domain"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="ontology-ai-tab-relationships"]').exists()).toBe(true);
  });

  it('persists an accepted relationship proposal as a Draft', async () => {
    suggestOntologyRelationships.mockResolvedValue({
      suggestions: [
        {
          id: 'sug-rel',
          confidence: 0.8,
          rationale: 'because',
          operation: {
            id: 'op-rel',
            targetId: 't1',
            relationship: {
              id: 'rel-1',
              fromTerm: { id: 't1', name: 'Isolated' },
              toTerm: { id: 't2', name: 'Connected' },
              relationshipType: { id: 'rt1', name: 'relatedTo' },
            },
          },
        },
      ],
    });
    createOntologyChangeSet.mockResolvedValue({ id: 'cs1', name: 'ai_sugrel', operations: [] });
    const wrapper = render();
    await wrapper.get('[data-testid="generate-relationship-suggestions"]').trigger('click');
    await flushPromises();
    const accept = wrapper.findAll('button').find((btn) => btn.text() === 'Add to Draft');
    expect(accept).toBeTruthy();
    await accept!.trigger('click');
    await flushPromises();
    expect(createOntologyChangeSet).toHaveBeenCalledWith(
      expect.objectContaining({
        name: 'ai_sugrel',
        displayName: 'AI Relationship Proposal',
        glossaries: ['Sales.Glossary'],
        state: 'DRAFT',
        undoCursor: 1,
      }),
    );
  });

  it('creates standards mapping proposals and keeps dismissal local', async () => {
    suggestOntologyMappings.mockResolvedValue({
      suggestions: [
        {
          id: 'sug-map',
          targetLabel: 'fibo:Customer',
          confidence: 0.9,
          rationale: 'match',
          operation: {
            id: 'op-map',
            targetId: 't1',
            mapping: { conceptIri: 'https://example.com/Customer', mappingType: 'EXACT_MATCH' },
          },
        },
      ],
    });
    const wrapper = render();
    await wrapper.get('[data-testid="ontology-ai-tab-mappings"]').trigger('click');
    const standards = wrapper.find('input');
    await standards.setValue('FIBO');
    await wrapper.get('[data-testid="generate-mapping-suggestions"]').trigger('click');
    await flushPromises();
    expect(wrapper.find('[data-testid="mapping-suggestion-sug-map"]').exists()).toBe(true);
    const dismiss = wrapper.findAll('button').find((btn) => btn.text() === 'Dismiss');
    await dismiss!.trigger('click');
    await flushPromises();
    expect(wrapper.find('[data-testid="mapping-suggestion-sug-map"]').exists()).toBe(false);
    expect(createOntologyChangeSet).not.toHaveBeenCalled();
  });

  it('always exposes generated SPARQL before handing it to the console', async () => {
    generateOntologySparql.mockResolvedValue({
      query: 'SELECT ?concept WHERE { ?concept a <http://www.w3.org/2004/02/skos/core#Concept> }',
      explanation: 'Lists concepts.',
    });
    const wrapper = render();
    await wrapper.get('[data-testid="ontology-ai-tab-query"]').trigger('click');
    await wrapper.find('textarea').setValue('Show every concept');
    await wrapper.get('[data-testid="generate-ontology-sparql"]').trigger('click');
    await flushPromises();
    expect(wrapper.get('[data-testid="ontology-ai-query-text"]').text()).toContain('SELECT ?concept');
    const open = wrapper.findAll('button').find((btn) => btn.text() === 'Open in Query Console');
    await open!.trigger('click');
    expect(wrapper.emitted('openQuery')?.[0]).toEqual([
      'SELECT ?concept WHERE { ?concept a <http://www.w3.org/2004/02/skos/core#Concept> }',
    ]);
  });

  it('requires explicit persistence after generating a domain Draft', async () => {
    generateOntologyDomainDraft.mockResolvedValue({
      draft: {
        name: 'domain-draft',
        displayName: 'Sales Domain',
        description: 'A draft',
        operations: [{ id: 'op1', operationType: 'CREATE_TERM', state: 'ACTIVE' }],
      },
    });
    createOntologyChangeSet.mockResolvedValue({ id: 'cs2', name: 'domain-draft', operations: [] });
    const wrapper = render();
    await wrapper.get('[data-testid="ontology-ai-tab-domain"]').trigger('click');
    const inputs = wrapper.findAll('input');
    await inputs[0].setValue('domain-draft');
    await inputs[1].setValue('Sales Domain');
    const areas = wrapper.findAll('textarea');
    await areas[0].setValue('A draft');
    await areas[1].setValue('Sales vocabulary');
    await wrapper.get('[data-testid="generate-domain-draft"]').trigger('click');
    await flushPromises();
    expect(createOntologyChangeSet).not.toHaveBeenCalled();
    await wrapper.get('[data-testid="create-generated-domain-draft"]').trigger('click');
    await flushPromises();
    expect(createOntologyChangeSet).toHaveBeenCalledWith(
      expect.objectContaining({ name: 'domain-draft', displayName: 'Sales Domain' }),
    );
  });
});
