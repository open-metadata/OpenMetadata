/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

import type { SavedSparqlQuery } from '@/api/sparql';
import type { RelationshipType } from '@/api/relationshipTypes';
import type { OntologyGraphData, OntologyGraphNode } from '@/features/ontology/ontologyGraph';

export const ONTOLOGY_SPARQL_PREFIXES =
  'PREFIX om: <https://open-metadata.org/ontology/>';

export const NEW_ONTOLOGY_QUERY = `${ONTOLOGY_SPARQL_PREFIXES}

SELECT ?conceptFqn WHERE {
  ?concept a om:GlossaryTerm ;
           om:fullyQualifiedName ?conceptFqn .
}
LIMIT 100`;

export const NEW_NATIVE_ONTOLOGY_QUERY = `PREFIX owl: <http://www.w3.org/2002/07/owl#>
PREFIX rdfs: <http://www.w3.org/2000/01/rdf-schema#>

SELECT ?concept ?label WHERE {
  ?concept a owl:Class .
  OPTIONAL { ?concept rdfs:label ?label }
}
ORDER BY ?concept
LIMIT 100`;

export const BUNDLED_GLOSSARY_QUERY_TEMPLATES: SavedSparqlQuery[] = [
  {
    id: '692cb99a-96fd-4f47-8f28-3d7e471ff001',
    name: 'All glossary terms',
    query: `PREFIX om: <https://open-metadata.org/ontology/>

SELECT ?conceptFqn WHERE {
  GRAPH <https://open-metadata.org/graph/knowledge> {
    ?concept a om:GlossaryTerm ;
             om:fullyQualifiedName ?conceptFqn .
  }
}
ORDER BY ?conceptFqn
LIMIT 100`,
    format: 'json',
    inference: 'none',
    savedAt: 0,
  },
  {
    id: '692cb99a-96fd-4f47-8f28-3d7e471ff002',
    name: 'Glossary term relationships',
    query: `PREFIX om: <https://open-metadata.org/ontology/>
PREFIX skos: <http://www.w3.org/2004/02/skos/core#>

SELECT ?sourceFqn ?relationship ?targetFqn WHERE {
  GRAPH <https://open-metadata.org/graph/knowledge> {
    ?source a om:GlossaryTerm ;
            om:fullyQualifiedName ?sourceFqn ;
            ?relationship ?target .
    ?target a om:GlossaryTerm ;
            om:fullyQualifiedName ?targetFqn .
    VALUES ?relationship {
      om:relatedTo om:antonym om:partOf om:hasPart
      om:calculatedFrom om:usedToCalculate skos:broader skos:narrower
      skos:exactMatch
    }
  }
}
ORDER BY ?sourceFqn ?relationship ?targetFqn
LIMIT 100`,
    format: 'json',
    inference: 'none',
    savedAt: 0,
  },
  {
    id: '692cb99a-96fd-4f47-8f28-3d7e471ff003',
    name: 'Isolated glossary terms',
    query: `PREFIX om: <https://open-metadata.org/ontology/>
PREFIX rdf: <http://www.w3.org/1999/02/22-rdf-syntax-ns#>

SELECT ?conceptFqn WHERE {
  GRAPH <https://open-metadata.org/graph/knowledge> {
    ?concept a om:GlossaryTerm ;
             om:fullyQualifiedName ?conceptFqn .
    FILTER NOT EXISTS {
      ?concept ?outgoing ?target .
      ?target a om:GlossaryTerm .
      FILTER(?outgoing != rdf:type)
    }
    FILTER NOT EXISTS {
      ?source ?incoming ?concept .
      ?source a om:GlossaryTerm .
      FILTER(?incoming != rdf:type)
    }
  }
}
ORDER BY ?conceptFqn
LIMIT 100`,
    format: 'json',
    inference: 'none',
    savedAt: 0,
  },
];

export interface OntologyQuerySuggestion {
  id: string;
  label: string;
  query: string;
}

const ONTOLOGY_NAMESPACE = 'https://open-metadata.org/ontology/';
const RDF_NAMESPACES: Record<string, string> = {
  om: ONTOLOGY_NAMESPACE,
  owl: 'http://www.w3.org/2002/07/owl#',
  rdf: 'http://www.w3.org/1999/02/22-rdf-syntax-ns#',
  rdfs: 'http://www.w3.org/2000/01/rdf-schema#',
  skos: 'http://www.w3.org/2004/02/skos/core#',
};
const MAX_ONTOLOGY_QUERY_SUGGESTIONS = 3;

function isTermNode(node: OntologyGraphNode): boolean {
  return node.type === 'glossaryTerm' || node.type === 'glossaryTermIsolated' || node.type === 'ontologyConcept';
}

function sameSavedQuery(left: SavedSparqlQuery, right: SavedSparqlQuery): boolean {
  return (
    left.id === right.id &&
    left.name === right.name &&
    left.query === right.query &&
    left.format === right.format &&
    left.inference === right.inference &&
    left.savedAt === right.savedAt
  );
}

export function isCanonicalGlossaryQueryTemplate(template: SavedSparqlQuery): boolean {
  return BUNDLED_GLOSSARY_QUERY_TEMPLATES.some((seed) => sameSavedQuery(template, seed));
}

function escapeSparqlString(value: string): string {
  return value.replace(/\\/g, '\\\\').replace(/"/g, '\\"').replace(/\r/g, '\\r').replace(/\n/g, '\\n');
}

function getRdfPredicate(relationType: string, relationDefinition?: RelationshipType): string {
  const configuredPredicate = relationDefinition?.rdfPredicate;
  if (configuredPredicate?.match(/^https?:\/\//)) {
    return `<${configuredPredicate.replace(/>/g, '%3E')}>`;
  }
  if (configuredPredicate) {
    const [prefix, localName] = configuredPredicate.split(':', 2);
    const namespace = RDF_NAMESPACES[prefix ?? ''];
    if (namespace && localName) {
      return `<${namespace}${localName}>`;
    }
  }
  return `<${ONTOLOGY_NAMESPACE}${encodeURIComponent(relationType)}>`;
}

export function buildOntologyQuerySuggestions(
  graphData: OntologyGraphData | null,
  selectedGlossaryIds: string[],
  relationTypes: RelationshipType[],
  limit = MAX_ONTOLOGY_QUERY_SUGGESTIONS,
): OntologyQuerySuggestion[] {
  if (!graphData || limit <= 0) {
    return [];
  }
  const selectedGlossaries = new Set(selectedGlossaryIds);
  const nodesById = new Map(graphData.nodes.filter(isTermNode).map((node) => [node.id, node]));
  const relationTypeByName = new Map(relationTypes.map((relationType) => [relationType.name, relationType]));
  const candidates = graphData.edges
    .map((edge) => ({
      edge,
      fromNode: nodesById.get(edge.source),
      toNode: nodesById.get(edge.target),
      relationDefinition: relationTypeByName.get(edge.relationType),
    }))
    .filter((candidate) => {
      const isConnectedCandidate =
        candidate.edge.relationType !== 'parentOf' &&
        candidate.fromNode !== undefined &&
        candidate.toNode?.fullyQualifiedName !== undefined;
      return (
        isConnectedCandidate &&
        (selectedGlossaries.size === 0 ||
          (candidate.fromNode?.glossaryId !== undefined && selectedGlossaries.has(candidate.fromNode.glossaryId)))
      );
    })
    .sort((left, right) => {
      const leftRelation = left.relationDefinition?.displayName ?? left.edge.label ?? left.edge.relationType;
      const rightRelation = right.relationDefinition?.displayName ?? right.edge.label ?? right.edge.relationType;
      return (
        leftRelation.localeCompare(rightRelation) ||
        (left.toNode?.label ?? '').localeCompare(right.toNode?.label ?? '') ||
        (left.fromNode?.label ?? '').localeCompare(right.fromNode?.label ?? '')
      );
    });
  const suggestions: typeof candidates = [];
  const selectedEdgeKeys = new Set<string>();
  const selectedRelationTypes = new Set<string>();
  const addCandidate = (candidate: (typeof candidates)[number]) => {
    const edgeKey = `${candidate.edge.source}:${candidate.edge.target}:${candidate.edge.relationType}`;
    if (suggestions.length >= limit || selectedEdgeKeys.has(edgeKey)) {
      return;
    }
    selectedEdgeKeys.add(edgeKey);
    selectedRelationTypes.add(candidate.edge.relationType);
    suggestions.push(candidate);
  };
  candidates.forEach((candidate) => {
    if (!selectedRelationTypes.has(candidate.edge.relationType)) {
      addCandidate(candidate);
    }
  });
  candidates.forEach(addCandidate);

  return suggestions.map(({ edge, toNode, relationDefinition }): OntologyQuerySuggestion => {
    const relationLabel = relationDefinition?.displayName ?? edge.label ?? edge.relationType;
    const targetFqn = toNode?.fullyQualifiedName ?? '';
    const predicate = getRdfPredicate(edge.relationType, relationDefinition);
    return {
      id: `ontology-${edge.relationType}-${edge.target}`.replace(/[^a-zA-Z0-9-]/g, '-'),
      label: `${relationLabel}: ${toNode?.label ?? targetFqn}`,
      query: `${ONTOLOGY_SPARQL_PREFIXES}

SELECT ?conceptFqn WHERE {
  ?concept ${predicate} ?relatedConcept ;
           om:fullyQualifiedName ?conceptFqn .
  ?relatedConcept om:fullyQualifiedName "${escapeSparqlString(targetFqn)}" .
}
LIMIT 100`,
    };
  });
}
