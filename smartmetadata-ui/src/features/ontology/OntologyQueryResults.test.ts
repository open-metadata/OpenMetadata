/**
 * Copyright 2026 SmartMetadata authors.
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

import { mount } from '@vue/test-utils';
import Antd from 'ant-design-vue';
import { describe, expect, it, vi } from 'vitest';
import { createTestI18n } from '@/test/i18n';
import type { SparqlPlaygroundResult } from '@/api/sparql';
import type { OntologyGraphData } from './ontologyGraph';
import OntologyQueryResults from './OntologyQueryResults.vue';

const SOURCE_URI =
  'https://open-metadata.org/entity/glossaryTerm/00000000-0000-0000-0000-000000000101';
const TARGET_URI =
  'https://open-metadata.org/entity/glossaryTerm/00000000-0000-0000-0000-000000000102';
const PREDICATE_URI = 'https://open-metadata.org/ontology/relatedTo';

vi.mock('./OntologyGraphCanvas.vue', () => ({
  default: {
    name: 'OntologyGraphCanvas',
    props: [
      'graph',
      'canEdit',
      'settings',
      'onNodeClick',
      'onNodeDoubleClick',
      'onPaneClick',
      'onEdgeClick',
    ],
    template: '<div data-testid="query-result-graph-canvas-stub" />',
  },
}));

function playgroundResult(
  vars: string[],
  bindings: Array<Record<string, { type: string; value: string; datatype?: string }>>,
): SparqlPlaygroundResult {
  return {
    body: '',
    contentType: 'application/sparql-results+json',
    durationMs: 12,
    format: 'json',
    parsed: {
      head: { vars },
      results: { bindings },
    },
  };
}

const knownGraph: OntologyGraphData = {
  edges: [],
  nodes: [
    {
      id: '00000000-0000-0000-0000-000000000101',
      label: 'Operational Risk',
      type: 'glossaryTerm',
    },
  ],
};

const relationTypes = [
  {
    characteristics: [] as const,
    displayName: 'Related To',
    id: 'relationship-type-1',
    name: 'relatedTo',
    rdfPredicate: PREDICATE_URI,
  },
];

const tripleResult = playgroundResult(
  ['source', 'predicate', 'target'],
  [
    {
      predicate: { type: 'uri', value: PREDICATE_URI },
      source: { type: 'uri', value: SOURCE_URI },
      target: { type: 'uri', value: TARGET_URI },
    },
  ],
);

function mountResults(
  result: SparqlPlaygroundResult,
  extras: { graphData?: OntologyGraphData | null; relationTypes?: typeof relationTypes } = {},
) {
  return mount(OntologyQueryResults, {
    global: {
      plugins: [Antd, createTestI18n()],
    },
    props: {
      result,
      graphData: extras.graphData ?? knownGraph,
      relationTypes: extras.relationTypes ?? relationTypes,
    },
  });
}

describe('OntologyQueryResults official graph subgraph', () => {
  it('shows the official table/graph toggle only when bindings form a graph', () => {
    const wrapper = mountResults(tripleResult);

    expect(wrapper.find('[data-testid="ontology-sparql-result-view"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="ontology-sparql-result-graph"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="ontology-sparql-result-table"]').exists()).toBe(true);
  });

  it('renders the official graph testid on the existing OntologyGraphCanvas path', async () => {
    const wrapper = mountResults(tripleResult);
    const buttons = wrapper.findAll('[data-testid="ontology-sparql-result-view"] .ant-radio-button-wrapper');
    const graphButton = buttons.find((button) => button.text().toLowerCase().includes('graph'));
    expect(graphButton).toBeTruthy();
    await graphButton!.find('input').setValue();
    await graphButton!.trigger('click');

    const graph = wrapper.find('[data-testid="ontology-sparql-result-graph"]');
    expect(graph.exists()).toBe(true);
    const canvas = wrapper.getComponent({ name: 'OntologyGraphCanvas' });
    expect(canvas.props('canEdit')).toBe(false);
    expect(canvas.props('settings')).toEqual({
      layout: 'Circular',
      showEdgeLabels: true,
    });
    // Official OntologyQueryResults: onNodeClick / onNodeDoubleClick /
    // onPaneClick are NO_OP; there is no official query-result edge
    // selection path either.
    expect(typeof canvas.props('onNodeClick')).toBe('function');
    expect(typeof canvas.props('onNodeDoubleClick')).toBe('function');
    expect(typeof canvas.props('onPaneClick')).toBe('function');
    expect(typeof canvas.props('onEdgeClick')).toBe('function');
    expect(canvas.props('graph')).toEqual({
      edges: [
        {
          id: `${SOURCE_URI}\u0000${PREDICATE_URI}\u0000${TARGET_URI}`,
          label: 'Related To',
          relationType: PREDICATE_URI,
          source: SOURCE_URI,
          target: TARGET_URI,
        },
      ],
      nodes: expect.arrayContaining([
        expect.objectContaining({ id: SOURCE_URI, label: 'Operational Risk' }),
        expect.objectContaining({ id: TARGET_URI }),
      ]),
    });
    expect(wrapper.find('ul').exists()).toBe(false);
  });

  it('does not offer a graph view for scalar or two-column non-URI results', () => {
    const scalar = mountResults(
      playgroundResult(
        ['count'],
        [
          {
            count: {
              datatype: 'http://www.w3.org/2001/XMLSchema#integer',
              type: 'literal',
              value: '12',
            },
          },
        ],
      ),
    );
    expect(scalar.find('[data-testid="ontology-sparql-result-view"]').exists()).toBe(false);
    expect(scalar.find('[data-testid="ontology-sparql-chips"]').exists()).toBe(true);

    const twoColumn = mountResults(
      playgroundResult(
        ['name', 'count'],
        [
          {
            count: { type: 'literal', value: '12' },
            name: { type: 'literal', value: 'Sales.Customer' },
          },
        ],
      ),
    );
    expect(twoColumn.find('[data-testid="ontology-sparql-result-view"]').exists()).toBe(false);
    expect(twoColumn.find('[data-testid="ontology-sparql-result-table"]').exists()).toBe(true);
  });
});
