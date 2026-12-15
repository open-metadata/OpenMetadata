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

import { LineageDirection } from '../../generated/api/lineage/lineageDirection';
import { PipelineViewMode } from '../../generated/configuration/lineageSettings';
import {
  getLineageDomainQuery,
  getLineageQueryFilter,
  getLineageSearchMatches,
  getLineageSearchQuery,
  getLoadMoreRequest,
  getQueryFilterWithFqn,
  getRevealAdditions,
} from './LineageQuery.utils';
import { getLineageDomainScope } from './LineageUtils';

describe('getLoadMoreRequest', () => {
  const graph = {
    upstreamDepth: 2,
    downstreamDepth: 3,
    nodesPerLayer: 50,
    pipelineViewMode: PipelineViewMode.Node,
  };
  const root = { fqn: 'svc.db.schema.root', entityType: 'table' };
  const parent = { fqn: 'svc.db.schema.parent', entityType: 'table' };

  it('asks the parent for one level below it when the graph is not filtered', () => {
    expect(
      getLoadMoreRequest({
        lineageConfig: graph,
        direction: LineageDirection.Downstream,
        isFiltered: false,
        root,
        parent,
        parentDepth: 1,
      })
    ).toEqual({
      ...parent,
      config: { ...graph, upstreamDepth: 0, downstreamDepth: 1 },
      baseDepth: 1,
    });
  });

  it('asks the root walk for the children of the parent when filtered', () => {
    expect(
      getLoadMoreRequest({
        lineageConfig: graph,
        direction: LineageDirection.Downstream,
        isFiltered: true,
        root,
        parent,
        parentDepth: 1,
      })
    ).toEqual({
      ...root,
      parentFqn: parent.fqn,
      config: { ...graph, upstreamDepth: 0, downstreamDepth: 3 },
      baseDepth: 0,
    });
  });

  it('walks the graph upstream depth for an upstream parent when filtered', () => {
    expect(
      getLoadMoreRequest({
        lineageConfig: graph,
        direction: LineageDirection.Upstream,
        isFiltered: true,
        root,
        parent,
        parentDepth: -1,
      }).config
    ).toEqual({ ...graph, upstreamDepth: 2, downstreamDepth: 0 });
  });
});

describe('getQueryFilterWithFqn', () => {
  it('adds the node to the filters already selected', () => {
    const selected = JSON.stringify({
      query: { bool: { must: [{ term: { serviceType: 'looker' } }] } },
    });

    expect(JSON.parse(getQueryFilterWithFqn(selected, 'svc.view'))).toEqual({
      query: {
        bool: {
          must: [
            { term: { serviceType: 'looker' } },
            { term: { fullyQualifiedName: 'svc.view' } },
          ],
        },
      },
    });
  });

  it('narrows an unfiltered graph to the node', () => {
    expect(JSON.parse(getQueryFilterWithFqn('', 'svc.view'))).toEqual({
      query: { bool: { must: [{ term: { fullyQualifiedName: 'svc.view' } }] } },
    });
  });
});

describe('getLineageSearchMatches', () => {
  const bucket = (source: Record<string, string>) => ({
    key: source.fullyQualifiedName.toLowerCase(),
    doc_count: 1,
    'top_hits#top': { hits: { hits: [{ _source: source }] } },
  });

  it('returns each matched document once, keeping its case', () => {
    const view = { fullyQualifiedName: 'Svc.View', name: 'View' };
    const other = { fullyQualifiedName: 'Svc.Other', displayName: 'View B' };

    expect(
      getLineageSearchMatches([
        { 'sterms#fullyQualifiedName': { buckets: [bucket(view)] } },
        {
          'sterms#displayName.keyword': {
            buckets: [bucket(view), bucket(other)],
          },
        },
      ])
    ).toEqual([view, other]);
  });

  it('skips buckets without a document', () => {
    expect(
      getLineageSearchMatches([
        {
          'sterms#fullyQualifiedName': {
            buckets: [{ key: 'x', doc_count: 1 }],
          },
        },
      ])
    ).toEqual([]);
  });
});

describe('getRevealAdditions', () => {
  const node = (fqn: string, count: number) => ({
    entity: { id: fqn, type: 'table', fullyQualifiedName: fqn },
    paging: { entityDownstreamCount: count },
  });
  const edge = (from: string, to: string) => ({
    fromEntity: { id: from, type: 'table', fullyQualifiedName: from },
    toEntity: { id: to, type: 'table', fullyQualifiedName: to },
  });

  it('adds only what is not drawn, marking edges and clearing node counts', () => {
    const additions = getRevealAdditions(
      { nodes: { root: node('root', 13) }, edges: { e1: edge('root', 'a') } },
      {
        nodes: { root: node('root', 1), far: node('far', 4) },
        edges: { e1: edge('root', 'a'), e2: edge('root', 'far') },
      }
    );

    expect(additions.nodes).toEqual({
      far: {
        ...node('far', 4),
        paging: { entityDownstreamCount: 0, entityUpstreamCount: 0 },
      },
    });
    expect(additions.edges).toEqual({
      e2: { ...edge('root', 'far'), revealed: true },
    });
  });
});

describe('getLineageQueryFilter', () => {
  const service = [
    {
      key: 'serviceType',
      label: 'Service Type',
      value: [{ key: 'looker', label: 'Looker' }],
    },
  ];

  it('scopes the selected filters to the domain and its sub-domains', () => {
    expect(JSON.parse(getLineageQueryFilter(service, 'Sales'))).toEqual({
      query: {
        bool: {
          must: [
            { bool: { should: [{ term: { serviceType: 'looker' } }] } },
            {
              bool: {
                should: [
                  { term: { 'domains.fullyQualifiedName': 'Sales' } },
                  { prefix: { 'domains.fullyQualifiedName': 'Sales.' } },
                ],
                minimum_should_match: 1,
              },
            },
          ],
        },
      },
    });
  });

  it('is the selected filters alone without a domain', () => {
    expect(JSON.parse(getLineageQueryFilter(service))).toEqual({
      query: {
        bool: {
          must: [{ bool: { should: [{ term: { serviceType: 'looker' } }] } }],
        },
      },
    });
    expect(getLineageQueryFilter([])).toBe('');
  });

  it('scopes only a domain-restricted user with a chosen domain', () => {
    expect(getLineageDomainScope(true, 'Sales')).toBe('Sales');
    expect(getLineageDomainScope(false, 'Sales')).toBeUndefined();
    expect(getLineageDomainScope(true, 'All Domains')).toBeUndefined();
    expect(getLineageDomainQuery()).toBeUndefined();
  });
});

describe('getLineageSearchQuery', () => {
  const nameMatch = (pattern: string) => ({
    bool: {
      should: [
        {
          wildcard: {
            fullyQualifiedName: { value: pattern, case_insensitive: true },
          },
        },
        {
          wildcard: {
            'displayName.keyword': { value: pattern, case_insensitive: true },
          },
        },
      ],
      minimum_should_match: 1,
    },
  });

  it('matches the text in the FQN or the display name, escaping wildcards', () => {
    expect(JSON.parse(getLineageSearchQuery('View*Dim?'))).toEqual({
      query: { bool: { must: [nameMatch('*view\\*dim\\?*')] } },
    });
  });

  it('keeps the graph filter alongside the name match', () => {
    const graph = JSON.stringify({
      query: { term: { serviceType: 'looker' } },
    });

    expect(JSON.parse(getLineageSearchQuery('view', graph))).toEqual({
      query: {
        bool: {
          must: [nameMatch('*view*'), { term: { serviceType: 'looker' } }],
        },
      },
    });
  });
});
