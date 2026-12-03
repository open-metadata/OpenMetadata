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
import type { Edge } from 'reactflow';
import type { ArchitectureLayer } from '../../generated/configuration/lineageSettings';

/**
 * Architecture layers on the lineage canvas.
 * See ADR:2026-12-02-lineage-architecture-layers-are-ordered-fqn-pattern-groups.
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

/**
 * Builds a function that returns the layer an FQN belongs to: the first layer,
 * in layer order, with a pattern that matches it. Patterns are compiled once,
 * so the returned function can be called for every node of a large graph.
 */
export const createArchitectureLayerMatcher = (
  layers: ArchitectureLayer[] = []
) => {
  const compiled = layers.map((layer, index) => ({
    layer,
    index,
    patterns: layer.fqnPatterns.map(fqnGlobToRegExp),
  }));

  return (fqn?: string): MatchedArchitectureLayer | undefined => {
    if (!fqn) {
      return undefined;
    }

    const match = compiled.find(({ patterns }) =>
      patterns.some((pattern) => pattern.test(fqn))
    );

    return match ? { layer: match.layer, index: match.index } : undefined;
  };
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
  '#1570ef',
  '#7a5af8',
  '#099250',
  '#dd2590',
  '#0e9384',
  '#4e5ba6',
  '#667085',
  '#6938ef',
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
 * Returns the ids of the canvas edges that go against the layer order. Column
 * edges are skipped: their table edge already carries the issue.
 */
export const getLayerOrderIssueEdgeIds = (
  edges: Edge[],
  matchLayer: (fqn?: string) => MatchedArchitectureLayer | undefined
): Set<string> => {
  const issueEdgeIds = new Set<string>();

  edges.forEach((edge) => {
    if (edge.data?.isColumnLineage) {
      return;
    }

    const upstream = matchLayer(
      edge.data?.edge?.fromEntity?.fullyQualifiedName
    );
    const downstream = matchLayer(
      edge.data?.edge?.toEntity?.fullyQualifiedName
    );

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
