/**
 * Copyright 2026 SmartMetadata authors.
 * Licensed under the Apache License, Version 2.0.
 *
 * Official OntologyExplorer view-mode filtering (overview / hierarchy /
 * cross-glossary) over the already-loaded glossary graph. Hierarchy
 * keeps official hierarchical relation types from
 * hierarchyGraphBuilder.ts; cross-glossary keeps edges whose ends
 * belong to different glossaries.
 */
import type { OntologyGraphData, OntologyGraphEdge, OntologyGraphNode } from './ontologyGraph';
export type GraphViewMode = 'overview' | 'hierarchy' | 'crossGlossary';

const HIERARCHICAL_RELATION_TYPES = new Set([
  'broader',
  'narrower',
  'partof',
  'haspart',
  'isa',
  'subclassof',
  'superclassof',
  'parentof',
]);

function normalizeRelation(relationType: string): string {
  const raw = relationType.toLowerCase();
  const local = raw.split(/[#\/:]/).pop() ?? raw;
  return local.replace(/[^a-z0-9]/g, '');
}

export function isHierarchicalRelation(relationType: string): boolean {
  const normalized = normalizeRelation(relationType);
  return [...HIERARCHICAL_RELATION_TYPES].some(
    (token) => normalized === token || normalized.endsWith(token),
  );
}

export function filterGlossaryExplorerGraph(
  graph: OntologyGraphData,
  options: {
    viewMode: GraphViewMode;
    selectedGlossaryIds: readonly string[];
    selectedRelationTypes: readonly string[];
    isolatedOnly: boolean;
  },
): OntologyGraphData {
  let nodes: OntologyGraphNode[] = [...graph.nodes];
  let edges: OntologyGraphEdge[] = [...graph.edges];

  if (options.selectedGlossaryIds.length) {
    const allowed = new Set(options.selectedGlossaryIds);
    nodes = nodes.filter((node) => !node.glossaryId || allowed.has(node.glossaryId));
    const ids = new Set(nodes.map((node) => node.id));
    edges = edges.filter((edge) => ids.has(edge.source) && ids.has(edge.target));
  }
  if (options.selectedRelationTypes.length) {
    const allowed = new Set(options.selectedRelationTypes);
    edges = edges.filter((edge) => allowed.has(edge.relationType) || allowed.has(normalizeRelation(edge.relationType)));
  }
  if (options.viewMode === 'hierarchy') {
    edges = edges.filter((edge) => isHierarchicalRelation(edge.relationType));
  }
  if (options.viewMode === 'crossGlossary') {
    const groupOf = new Map(nodes.map((node) => [node.id, node.glossaryId ?? node.group]));
    edges = edges.filter((edge) => {
      const left = groupOf.get(edge.source);
      const right = groupOf.get(edge.target);
      return Boolean(left && right && left !== right);
    });
  }
  if (options.isolatedOnly) {
    const connected = new Set<string>();
    for (const edge of edges) {
      connected.add(edge.source);
      connected.add(edge.target);
    }
    nodes = nodes.filter((node) => !connected.has(node.id));
    edges = [];
  } else if (options.viewMode !== 'overview' || options.selectedRelationTypes.length) {
    const connected = new Set<string>();
    for (const edge of edges) {
      connected.add(edge.source);
      connected.add(edge.target);
    }
    if (options.viewMode === 'hierarchy' || options.viewMode === 'crossGlossary') {
      nodes = nodes.filter((node) => connected.has(node.id));
    }
  }
  return { nodes, edges };
}
