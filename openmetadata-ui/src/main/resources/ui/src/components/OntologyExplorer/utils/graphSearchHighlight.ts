/*
 *  Copyright 2026 Collate.
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
import { includes, toLower } from 'lodash';
import { Glossary } from '../../../generated/entity/data/glossary';
import { RelationshipType } from '../../../generated/entity/data/relationshipType';
import { OntologyNode } from '../OntologyExplorer.interface';

export interface GraphSearchHighlightInput {
  active: boolean;
  highlightedNodeIds: readonly string[];
  highlightedEdgeKeys: readonly string[];
  highlightedGlossaryIds: readonly string[];
}

export interface EdgeForSearch {
  from: string;
  to: string;
  relationType: string;
}

function normalize(text: string): string {
  return toLower(text).normalize('NFD').replace(/\p{M}/gu, '');
}

function textMatches(query: string, value: string | undefined): boolean {
  if (!value) {
    return false;
  }

  return includes(normalize(value), query);
}

export function ontologyEdgeKey(edge: EdgeForSearch): string {
  return `${edge.from}::${edge.to}::${edge.relationType}`;
}

/** Highlights the given matches and the edges that touch them. */
export function highlightMatchedNodes(
  edges: EdgeForSearch[],
  matchedNodeIds: readonly string[]
): GraphSearchHighlightInput {
  const matched = new Set(matchedNodeIds);

  return {
    active: true,
    highlightedNodeIds: [...matchedNodeIds],
    highlightedEdgeKeys: edges
      .filter((edge) => matched.has(edge.from) || matched.has(edge.to))
      .map(ontologyEdgeKey),
    highlightedGlossaryIds: [],
  };
}

/**
 * Single search box: highlights nodes, glossaries, and relation types whose
 * text matches. Entity matches remain the only bright nodes while their
 * incident edges retain context; relation matches also highlight both edge
 * endpoints.
 */
export function computeGraphSearchHighlight(
  nodes: OntologyNode[],
  edges: EdgeForSearch[],
  rawQuery: string,
  glossaries: Glossary[],
  relationTypes: RelationshipType[]
): GraphSearchHighlightInput | null {
  const query = normalize(rawQuery.trim());
  if (!query) {
    return null;
  }

  const entityMatchedNodeIds = new Set<string>();
  const highlightedGlossaryIds = new Set<string>();

  nodes.forEach((n) => {
    const matchesNodeIdentity =
      textMatches(query, n.id) ||
      textMatches(query, n.label) ||
      textMatches(query, n.originalLabel);
    if (
      matchesNodeIdentity ||
      textMatches(query, n.fullyQualifiedName) ||
      textMatches(query, n.description)
    ) {
      entityMatchedNodeIds.add(n.id);
    }
  });

  glossaries.forEach((g) => {
    const matchesGlossaryText =
      textMatches(query, g.name) ||
      textMatches(query, g.displayName) ||
      textMatches(query, g.fullyQualifiedName) ||
      textMatches(query, g.description);
    if (g.id && matchesGlossaryText) {
      highlightedGlossaryIds.add(g.id);
    }
  });
  nodes.forEach((n) => {
    if (n.type === 'glossary' && n.id && highlightedGlossaryIds.has(n.id)) {
      entityMatchedNodeIds.add(n.id);
    }
    if (n.glossaryId && highlightedGlossaryIds.has(n.glossaryId)) {
      entityMatchedNodeIds.add(n.id);
    }
  });

  const matchedRelationNames = new Set<string>();
  relationTypes.forEach((rt) => {
    if (
      textMatches(query, rt.name) ||
      textMatches(query, rt.displayName) ||
      textMatches(query, rt.description)
    ) {
      matchedRelationNames.add(rt.name);
    }
  });

  const relationMatchedEdgeKeys = new Set<string>();
  edges.forEach((e) => {
    if (
      matchedRelationNames.has(e.relationType) ||
      textMatches(query, e.relationType)
    ) {
      relationMatchedEdgeKeys.add(ontologyEdgeKey(e));
    }
  });

  const entityIncidentEdgeKeys = new Set<string>();
  edges.forEach((e) => {
    if (entityMatchedNodeIds.has(e.from) || entityMatchedNodeIds.has(e.to)) {
      entityIncidentEdgeKeys.add(ontologyEdgeKey(e));
    }
  });

  const highlightedEdgeKeys = new Set<string>([
    ...relationMatchedEdgeKeys,
    ...entityIncidentEdgeKeys,
  ]);

  const highlightedNodeIds = new Set<string>(entityMatchedNodeIds);
  edges.forEach((e) => {
    const key = ontologyEdgeKey(e);
    if (relationMatchedEdgeKeys.has(key)) {
      highlightedNodeIds.add(e.from);
      highlightedNodeIds.add(e.to);
    }
  });

  return {
    active: true,
    highlightedNodeIds: [...highlightedNodeIds].sort((a, b) =>
      a.localeCompare(b)
    ),
    highlightedEdgeKeys: [...highlightedEdgeKeys].sort((a, b) =>
      a.localeCompare(b)
    ),
    highlightedGlossaryIds: [...highlightedGlossaryIds].sort((a, b) =>
      a.localeCompare(b)
    ),
  };
}
