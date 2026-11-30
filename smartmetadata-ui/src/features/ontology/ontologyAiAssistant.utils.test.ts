/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { describe, expect, it } from 'vitest';
import type { OntologyGraphData } from '@/features/ontology/ontologyGraph';
import {
  buildMappingSourceTermIds,
  buildOntologyAiScope,
  glossaryFqn,
  mappingDraftOperation,
  proposalChangeSet,
  relationshipDraftOperation,
} from './ontologyAiAssistant';
import type { OntologyMappingSuggestion, OntologyRelationshipSuggestion } from '@/types/ontologyEdit';

const glossary = { id: 'g1', name: 'sales', fullyQualifiedName: 'Sales.Glossary' };

const graph: OntologyGraphData = {
  nodes: [
    { id: 't1', label: 'Isolated', type: 'glossaryTerm', glossaryId: 'g1' },
    { id: 't2', label: 'Connected', type: 'glossaryTerm', glossaryId: 'g1' },
    { id: 't3', label: 'Other', type: 'glossaryTerm', glossaryId: 'g1' },
    { id: 'x1', label: 'Foreign', type: 'glossaryTerm', glossaryId: 'g-other' },
  ],
  edges: [{ id: 'e1', source: 't2', target: 't3', relationType: 'relatedTo', edgeKind: 'ontology' }],
};

describe('OntologyAiAssistant utils', () => {
  it('prefers isolated glossary terms as relationship sources and keeps product source/target edges', () => {
    const scope = buildOntologyAiScope(graph, 'g1', [{ id: 'rt1' }, { id: 'rt2' }]);
    expect(scope.sourceTermIds).toEqual(['t1']);
    expect(scope.candidateTermIds).toEqual(['t2', 't3']);
    expect(scope.relationshipTypeIds).toEqual(['rt1', 'rt2']);
    expect(buildMappingSourceTermIds(graph, 'g1')).toEqual(['t1', 't2', 't3']);
  });

  it('builds official Draft payloads for relationship and mapping proposals', () => {
    const relationship: OntologyRelationshipSuggestion = {
      id: 'sug-rel',
      confidence: 0.8,
      rationale: 'because',
      operation: {
        id: 'op-rel',
        targetId: 't1',
        baseVersion: 3,
        relationship: {
          id: 'rel-1',
          fromTerm: { id: 't1', name: 'Isolated' },
          toTerm: { id: 't2', name: 'Connected' },
          relationshipType: { id: 'rt1', name: 'relatedTo' },
        },
      },
    };
    const mapping: OntologyMappingSuggestion = {
      id: 'sug-map',
      targetLabel: 'fibo:Customer',
      confidence: 0.9,
      rationale: 'match',
      operation: {
        id: 'op-map',
        targetId: 't1',
        mapping: {
          conceptIri: 'https://spec.edmcouncil.org/fibo/Customer',
          mappingType: 'ExactMatch',
          schemeIri: 'https://spec.edmcouncil.org/fibo',
          source: 'AI',
        },
      },
    };
    const relOp = relationshipDraftOperation(relationship);
    expect(relOp.operationType).toBe('ADD_RELATIONSHIP');
    expect(relOp.state).toBe('ACTIVE');
    expect(relOp.relationship).toMatchObject({
      id: 'rel-1',
      provenance: 'AiSuggested',
      status: 'Draft',
    });
    const mapOp = mappingDraftOperation(mapping);
    expect(mapOp.operationType).toBe('UPSERT_MAPPING');
    expect(mapOp.mapping).toMatchObject({ mappingType: 'EXACT_MATCH' });
    expect(proposalChangeSet(glossary, 'sug-rel', 'AI Relationship Proposal', 'desc', relOp)).toEqual({
      description: 'desc',
      displayName: 'AI Relationship Proposal',
      glossaries: ['Sales.Glossary'],
      name: 'ai_sugrel',
      operations: [relOp],
      state: 'DRAFT',
      undoCursor: 1,
    });
    expect(glossaryFqn({ id: 'g2', name: 'plain' })).toBe('plain');
  });
});
