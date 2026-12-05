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
import type { CSSProperties } from 'react';
import type { Edge, Node } from 'reactflow';
import type { ArchitectureLayer } from '../../generated/configuration/lineageSettings';

/**
 * Architecture layers on the lineage canvas.
 * See ADR:2026-12-02-lineage-architecture-layers-are-ordered-groups-matched-by-fqn-or-tag.
 */

export interface MatchedArchitectureLayer {
  layer: ArchitectureLayer;
  /** Position of the layer in the configured order, starting at 0. */
  index: number;
}

export type ArchitectureEdgeIssue = 'backward' | 'skipped';

const REGEXP_SPECIAL_CHARACTERS = /[.+^${}()|[\]\\]/g;

/**
 * Turns an FQN glob into a regular expression that matches the whole FQN,
 * ignoring case: `*` matches any run of characters, dots included, and `?`
 * matches one character.
 */
export const fqnGlobToRegExp = (pattern: string): RegExp => {
  const source = pattern
    .replace(REGEXP_SPECIAL_CHARACTERS, '\\$&')
    .replace(/\*/g, '.*')
    .replace(/\?/g, '.');

  return new RegExp(`^${source}$`, 'i');
};

/** The parts of an asset that decide its layer. */
export interface LayerSubject {
  fullyQualifiedName?: string;
  tags?: { tagFQN?: string }[];
}

export type ArchitectureLayerMatcher = (
  subject?: LayerSubject
) => MatchedArchitectureLayer | undefined;

/**
 * Builds a function that returns the layer an asset belongs to: the first
 * layer, in layer order, with a pattern that matches its FQN or a tag the asset
 * carries. Patterns are compiled once, so the returned function can be called
 * for every node of a large graph.
 */
export const createArchitectureLayerMatcher = (
  layers: ArchitectureLayer[] = []
): ArchitectureLayerMatcher => {
  const compiled = layers.map((layer, index) => ({
    layer,
    index,
    patterns: (layer.fqnPatterns ?? []).map(fqnGlobToRegExp),
    tags: new Set((layer.tags ?? []).map((tag) => tag.toLowerCase())),
  }));

  return (subject) => {
    const fqn = subject?.fullyQualifiedName;
    const assetTags = (subject?.tags ?? [])
      .map(({ tagFQN }) => tagFQN?.toLowerCase())
      .filter((tagFQN): tagFQN is string => Boolean(tagFQN));

    const match = compiled.find(
      ({ patterns, tags }) =>
        (fqn !== undefined && patterns.some((pattern) => pattern.test(fqn))) ||
        assetTags.some((tagFQN) => tags.has(tagFQN))
    );

    return match ? { layer: match.layer, index: match.index } : undefined;
  };
};

const matcherCache = new WeakMap<
  ArchitectureLayer[],
  ArchitectureLayerMatcher
>();

/**
 * The matcher for a layer list, built once per list: every node of the canvas
 * asks for it, and the settings hand back the same list until they change.
 */
export const getArchitectureLayerMatcher = (
  layers: ArchitectureLayer[]
): ArchitectureLayerMatcher => {
  let matcher = matcherCache.get(layers);

  if (!matcher) {
    matcher = createArchitectureLayerMatcher(layers);
    matcherCache.set(layers, matcher);
  }

  return matcher;
};

/**
 * Tells whether an edge goes against the layer order. Only edges whose ends
 * both have a layer are judged: `backward` when the downstream layer comes
 * before the upstream one, `skipped` when it is more than one step after it.
 */
export const getArchitectureEdgeIssue = (
  upstreamLayerIndex?: number,
  downstreamLayerIndex?: number
): ArchitectureEdgeIssue | undefined => {
  if (upstreamLayerIndex === undefined || downstreamLayerIndex === undefined) {
    return undefined;
  }

  if (downstreamLayerIndex < upstreamLayerIndex) {
    return 'backward';
  }

  if (downstreamLayerIndex - upstreamLayerIndex > 1) {
    return 'skipped';
  }

  return undefined;
};

/**
 * Colours for layers that set none, picked by layer position. Oranges and
 * browns are left out: they read like the layer-order warning on edges.
 */
export const ARCHITECTURE_LAYER_DEFAULT_COLORS = [
  'var(--tw-color-utility-blue-600)',
  'var(--tw-color-utility-purple-500)',
  'var(--tw-color-utility-success-600)',
  'var(--tw-color-utility-pink-600)',
  'var(--tw-color-utility-indigo-600)',
  'var(--tw-color-utility-blue-dark-600)',
  'var(--tw-color-utility-gray-500)',
  'var(--tw-color-utility-purple-600)',
];

export const getArchitectureLayerColor = ({
  layer,
  index,
}: MatchedArchitectureLayer) =>
  layer.color ??
  ARCHITECTURE_LAYER_DEFAULT_COLORS[
    index % ARCHITECTURE_LAYER_DEFAULT_COLORS.length
  ];

/**
 * Returns the ids of the canvas edges that go against the layer order. An
 * edge's ends are read from its nodes, which carry the assets' tags; an edge
 * whose node is not on the canvas falls back to the FQN on the edge. Column
 * edges are skipped: their table edge already carries the issue.
 */
export const getLayerOrderIssueEdgeIds = (
  edges: Edge[],
  nodes: Node[],
  matchLayer: ArchitectureLayerMatcher
): Set<string> => {
  const assetsByNodeId = new Map<string, LayerSubject | undefined>(
    nodes.map((node) => [node.id, node.data?.node])
  );
  const layerOf = (nodeId: string, fallback?: LayerSubject) =>
    matchLayer(assetsByNodeId.get(nodeId) ?? fallback);

  const issueEdgeIds = new Set<string>();

  edges.forEach((edge) => {
    if (edge.data?.isColumnLineage) {
      return;
    }

    const upstream = layerOf(edge.source, edge.data?.edge?.fromEntity);
    const downstream = layerOf(edge.target, edge.data?.edge?.toEntity);

    if (getArchitectureEdgeIssue(upstream?.index, downstream?.index)) {
      issueEdgeIds.add(edge.id);
    }
  });

  return issueEdgeIds;
};

/** Exposes a node's layer colour to its stylesheet as `--architecture-layer-color`. */
export const getArchitectureLayerNodeStyle = (
  match?: MatchedArchitectureLayer
): CSSProperties | undefined =>
  match
    ? ({
        '--architecture-layer-color': getArchitectureLayerColor(match),
      } as CSSProperties)
    : undefined;
