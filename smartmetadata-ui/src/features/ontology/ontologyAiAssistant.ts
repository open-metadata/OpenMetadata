/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

/**
 * Official OntologyAiAssistant.utils: scope selection and Draft
 * payloads for relationship / mapping proposals.
 */
import type { OntologyGraphData, OntologyGraphEdge, OntologyGraphNode } from '@/features/ontology/ontologyGraph';
import type {
  CreateOntologyChangeSetRequest,
  OntologyChangeOperation,
  OntologyMappingSuggestion,
  OntologyRelationshipSuggestion,
} from '@/types/ontologyEdit';

const MAX_RELATIONSHIP_SOURCES = 5;
const MAX_SOURCE_TERMS = 25;
const ONTOLOGY_EDGE_KIND = 'ontology';
const GLOSSARY_TERM_TYPE_PREFIX = 'glossaryTerm';

export interface OntologyAiGlossary {
  id: string;
  name: string;
  fullyQualifiedName?: string;
  displayName?: string;
}

export interface OntologyAiRelationshipType {
  id: string;
}

export interface OntologyAiScope {
  candidateTermIds: string[];
  relationshipTypeIds: string[];
  sourceTermIds: string[];
}

const NODE_TERM_ID = (node: OntologyGraphNode): string => {
  const withTerm = node as OntologyGraphNode & { termId?: string };
  return withTerm.termId ?? node.entityRef?.id ?? node.id;
};

const isOntologyTerm = (node: OntologyGraphNode, glossaryId: string): boolean =>
  node.glossaryId === glossaryId && Boolean(node.type?.startsWith(GLOSSARY_TERM_TYPE_PREFIX));

const ontologyTermNodes = (
  graphData: OntologyGraphData | null,
  glossaryId: string,
): OntologyGraphNode[] => (graphData?.nodes ?? []).filter((node) => isOntologyTerm(node, glossaryId));

const edgeEnds = (edge: OntologyGraphEdge): [string, string] => {
  const loose = edge as OntologyGraphEdge & { from?: string; to?: string };
  return [loose.source ?? loose.from ?? '', loose.target ?? loose.to ?? ''];
};

const connectedTermIds = (graphData: OntologyGraphData | null): Set<string> => {
  const connectedIds = new Set<string>();
  (graphData?.edges ?? [])
    .filter((edge) => !edge.edgeKind || edge.edgeKind === ONTOLOGY_EDGE_KIND)
    .forEach((edge) => {
      const [from, to] = edgeEnds(edge);
      if (from) {
        connectedIds.add(from);
      }
      if (to) {
        connectedIds.add(to);
      }
    });
  return connectedIds;
};

const relationshipSourceNodes = (
  graphData: OntologyGraphData | null,
  nodes: OntologyGraphNode[],
): OntologyGraphNode[] => {
  const connectedIds = connectedTermIds(graphData);
  const isolatedNodes = nodes.filter((node) => !connectedIds.has(NODE_TERM_ID(node)));
  const preferredNodes = isolatedNodes.length > 0 ? isolatedNodes : nodes;
  const sourceCount = Math.min(MAX_RELATIONSHIP_SOURCES, Math.max(nodes.length - 1, 0));
  return preferredNodes.slice(0, sourceCount);
};

export const buildOntologyAiScope = (
  graphData: OntologyGraphData | null,
  glossaryId: string,
  relationshipTypes: OntologyAiRelationshipType[],
): OntologyAiScope => {
  const nodes = ontologyTermNodes(graphData, glossaryId);
  const sourceNodes = relationshipSourceNodes(graphData, nodes);
  const sourceIds = new Set(sourceNodes.map(NODE_TERM_ID));
  return {
    candidateTermIds: nodes
      .filter((node) => !sourceIds.has(NODE_TERM_ID(node)))
      .map(NODE_TERM_ID)
      .slice(0, 100),
    relationshipTypeIds: relationshipTypes.map((relationshipType) => relationshipType.id).slice(0, MAX_SOURCE_TERMS),
    sourceTermIds: sourceNodes.map(NODE_TERM_ID).slice(0, MAX_SOURCE_TERMS),
  };
};

export const buildMappingSourceTermIds = (
  graphData: OntologyGraphData | null,
  glossaryId: string,
): string[] => ontologyTermNodes(graphData, glossaryId).map(NODE_TERM_ID).slice(0, MAX_SOURCE_TERMS);

const CANONICAL_MAPPING_TYPES = new Set([
  'BROAD_MATCH',
  'CLOSE_MATCH',
  'EXACT_MATCH',
  'NARROW_MATCH',
  'RELATED_MATCH',
  'SAME_AS',
]);

const canonicalMappingType = (mappingType: unknown): string => {
  const value = String(mappingType ?? '');
  if (CANONICAL_MAPPING_TYPES.has(value)) {
    return value;
  }
  const fromPascal: Record<string, string> = {
    BroadMatch: 'BROAD_MATCH',
    CloseMatch: 'CLOSE_MATCH',
    ExactMatch: 'EXACT_MATCH',
    NarrowMatch: 'NARROW_MATCH',
    RelatedMatch: 'RELATED_MATCH',
    SameAs: 'SAME_AS',
  };
  return fromPascal[value] ?? value;
};

export const relationshipDraftOperation = (
  suggestion: OntologyRelationshipSuggestion,
): OntologyChangeOperation => {
  const operation = suggestion.operation;
  const relationship = operation.relationship as Record<string, unknown> | undefined;
  if (!relationship) {
    throw new Error('Relationship suggestion has no relationship payload');
  }
  return {
    baseVersion: typeof operation.baseVersion === 'number' ? operation.baseVersion : undefined,
    id: String(operation.id ?? suggestion.id),
    operationType: 'ADD_RELATIONSHIP',
    relationship: {
      createdAt: relationship.createdAt,
      createdBy: relationship.createdBy,
      fromTerm: relationship.fromTerm,
      id: relationship.id,
      provenance: 'AiSuggested',
      relationshipType: relationship.relationshipType,
      status: 'Draft',
      toTerm: relationship.toTerm,
    },
    state: 'ACTIVE',
    targetId: typeof operation.targetId === 'string' ? operation.targetId : undefined,
  };
};

export const mappingDraftOperation = (suggestion: OntologyMappingSuggestion): OntologyChangeOperation => {
  const operation = suggestion.operation;
  const mapping = operation.mapping as Record<string, unknown> | undefined;
  if (!mapping) {
    throw new Error('Mapping suggestion has no mapping payload');
  }
  return {
    baseVersion: typeof operation.baseVersion === 'number' ? operation.baseVersion : undefined,
    id: String(operation.id ?? suggestion.id),
    mapping: {
      conceptIri: mapping.conceptIri,
      mappingType: canonicalMappingType(mapping.mappingType),
      schemeIri: mapping.schemeIri,
      source: mapping.source,
    },
    operationType: 'UPSERT_MAPPING',
    state: 'ACTIVE',
    targetId: typeof operation.targetId === 'string' ? operation.targetId : undefined,
  };
};

export const proposalChangeSet = (
  glossary: OntologyAiGlossary,
  suggestionId: string,
  displayName: string,
  description: string,
  operation: OntologyChangeOperation,
): CreateOntologyChangeSetRequest => ({
  description,
  displayName,
  glossaries: [glossaryFqn(glossary)],
  name: `ai_${suggestionId.replaceAll('-', '')}`,
  operations: [operation],
  state: 'DRAFT',
  undoCursor: 1,
});

export const glossaryFqn = (glossary: OntologyAiGlossary): string =>
  glossary.fullyQualifiedName ?? glossary.name;
