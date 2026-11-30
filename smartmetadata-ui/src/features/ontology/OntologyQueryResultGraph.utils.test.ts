/**
 * Copyright 2026 SmartMetadata authors.
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

import type { RelationshipType } from '@/api/relationshipTypes';
import { buildGraphFromSparqlBindings } from './OntologyQueryResultGraph.utils';

const SOURCE_URI =
  'https://open-metadata.org/entity/glossaryTerm/00000000-0000-0000-0000-000000000101';
const TARGET_URI =
  'https://open-metadata.org/entity/glossaryTerm/00000000-0000-0000-0000-000000000102';
const PREDICATE_URI = 'https://open-metadata.org/ontology/relatedTo';
const tripleRow = {
  predicate: { type: 'uri', value: PREDICATE_URI },
  source: { type: 'uri', value: SOURCE_URI },
  target: { type: 'uri', value: TARGET_URI },
};

function relationshipType(overrides: Partial<RelationshipType>): RelationshipType {
  return {
    characteristics: [],
    id: 'relationship-type-1',
    name: 'relatedTo',
    ...overrides,
  };
}

describe('buildGraphFromSparqlBindings', () => {
  it('deduplicates triple rows and restores known concept labels', () => {
    const graph = buildGraphFromSparqlBindings(
      [tripleRow, tripleRow],
      ['source', 'predicate', 'target'],
      {
        edges: [],
        nodes: [
          {
            id: '00000000-0000-0000-0000-000000000101',
            label: 'Operational Risk',
            type: 'glossaryTerm',
          },
        ],
      },
      [
        relationshipType({
          displayName: 'Related To',
          rdfPredicate: PREDICATE_URI,
        }),
      ],
    );

    expect(graph.nodes).toHaveLength(2);
    expect(graph.nodes).toContainEqual(
      expect.objectContaining({ id: SOURCE_URI, label: 'Operational Risk' }),
    );
    expect(graph.edges).toEqual([
      {
        id: `${SOURCE_URI}\u0000${PREDICATE_URI}\u0000${TARGET_URI}`,
        label: 'Related To',
        relationType: PREDICATE_URI,
        source: SOURCE_URI,
        target: TARGET_URI,
      },
    ]);
  });

  it('does not manufacture graph edges from scalar results', () => {
    const graph = buildGraphFromSparqlBindings(
      [
        {
          count: {
            datatype: 'http://www.w3.org/2001/XMLSchema#integer',
            type: 'literal',
            value: '12',
          },
        },
      ],
      ['count'],
      null,
      [],
    );

    expect(graph).toEqual({ edges: [], nodes: [] });
  });
});
