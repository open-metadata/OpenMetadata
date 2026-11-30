/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { describe, expect, it } from 'vitest';
import type { OntologyGraphData } from '@/features/ontology/ontologyGraph';
import {
  BUNDLED_GLOSSARY_QUERY_TEMPLATES,
  buildOntologyQuerySuggestions,
  isCanonicalGlossaryQueryTemplate,
  NEW_NATIVE_ONTOLOGY_QUERY,
  NEW_ONTOLOGY_QUERY,
} from './ontologyQuerySuggestions';

describe('ontologyQuerySuggestions', () => {
  it('builds official compact rail suggestions from the product graph', () => {
    const graphData: OntologyGraphData = {
      nodes: [
        { id: 'a', label: 'Customer', type: 'glossaryTerm', fullyQualifiedName: 'Sales.Customer', glossaryId: 'g1' },
        { id: 'b', label: 'Order', type: 'glossaryTerm', fullyQualifiedName: 'Sales.Order', glossaryId: 'g1' },
      ],
      edges: [
        { id: 'e1', source: 'a', target: 'b', relationType: 'relatedTo', label: 'related to' },
      ],
    };
    const suggestions = buildOntologyQuerySuggestions(graphData, ['g1'], []);
    expect(suggestions).toHaveLength(1);
    expect(suggestions[0]?.label).toContain('Order');
    expect(suggestions[0]?.query).toContain('Sales.Order');
    expect(suggestions[0]?.query).toContain('om:fullyQualifiedName');
  });

  it('returns no suggestions without graph data', () => {
    expect(buildOntologyQuerySuggestions(null, [], [])).toEqual([]);
  });

  it('recognizes official bundled glossary templates and keeps the official new-query texts', () => {
    expect(isCanonicalGlossaryQueryTemplate(BUNDLED_GLOSSARY_QUERY_TEMPLATES[0]!)).toBe(true);
    expect(isCanonicalGlossaryQueryTemplate({ ...BUNDLED_GLOSSARY_QUERY_TEMPLATES[0]!, name: 'edited' })).toBe(false);
    expect(NEW_ONTOLOGY_QUERY).toContain('om:GlossaryTerm');
    expect(NEW_NATIVE_ONTOLOGY_QUERY).toContain('owl:Class');
  });
});
