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
import { QueryClient } from '@tanstack/react-query';
import { TabSpecificField } from '../../enums/entity.enum';
import {
  getGlossariesList,
  getGlossaryTerms,
  getGlossaryTermsByIds,
  ListGlossaryTermsParams,
  searchGlossaryTermsPaginated,
  SearchGlossaryTermsParams,
} from '../glossaryAPI';
import { getMetrics } from '../metricsAPI';

// Its own namespace, so invalidating the graph never touches glossary detail queries.
export const ONTOLOGY_GRAPH_QUERY_KEY = ['ontology-graph'] as const;

// The glossary list and metrics rarely change between visits to the graph.
const ONTOLOGY_CATALOGUE_STALE_TIME = 5 * 60 * 1000;

// Term pages change whenever a term or relation is edited, including from the
// Terms tab, which does not invalidate this cache, so they go stale sooner.
const ONTOLOGY_TERMS_STALE_TIME = 60 * 1000;

// Every search query and neighbour id set gets its own entry, so entries are
// dropped as soon as they go stale and unused rather than after the app-wide
// 30 minutes. A failed request is not retried: a retry would keep sending
// requests after the explorer is left. ADR:2026-12-17-relations-graph-pages-100-terms-and-searches-on-the-server
const ONTOLOGY_CATALOGUE_CACHE = {
  staleTime: ONTOLOGY_CATALOGUE_STALE_TIME,
  gcTime: ONTOLOGY_CATALOGUE_STALE_TIME,
  retry: false,
};
const ONTOLOGY_TERMS_CACHE = {
  staleTime: ONTOLOGY_TERMS_STALE_TIME,
  gcTime: ONTOLOGY_TERMS_STALE_TIME,
  retry: false,
};

export const ontologyGlossaryPageQuery = (after?: string) => ({
  queryKey: [...ONTOLOGY_GRAPH_QUERY_KEY, 'glossaries', after ?? null],
  queryFn: () =>
    getGlossariesList({ fields: 'owners,tags,termCount', limit: 100, after }),
  ...ONTOLOGY_CATALOGUE_CACHE,
});

export const ontologyMetricsQuery = {
  queryKey: [...ONTOLOGY_GRAPH_QUERY_KEY, 'metrics'],
  queryFn: () => getMetrics({ fields: 'tags', limit: 300 }),
  ...ONTOLOGY_CATALOGUE_CACHE,
};

export const ontologyTermPageQuery = (params: ListGlossaryTermsParams) => ({
  queryKey: [...ONTOLOGY_GRAPH_QUERY_KEY, 'terms', params],
  queryFn: ({ signal }: { signal: AbortSignal }) =>
    getGlossaryTerms(params, signal),
  ...ONTOLOGY_TERMS_CACHE,
});

export const ontologyTermsByIdsQuery = (
  ids: string[],
  fields: TabSpecificField[]
) => ({
  queryKey: [...ONTOLOGY_GRAPH_QUERY_KEY, 'termsByIds', ids, fields],
  queryFn: ({ signal }: { signal: AbortSignal }) =>
    getGlossaryTermsByIds(ids, { fields }, signal),
  ...ONTOLOGY_TERMS_CACHE,
});

export const ontologyTermSearchQuery = (params: SearchGlossaryTermsParams) => ({
  queryKey: [...ONTOLOGY_GRAPH_QUERY_KEY, 'termSearch', params],
  queryFn: ({ signal }: { signal: AbortSignal }) =>
    searchGlossaryTermsPaginated(params, signal),
  ...ONTOLOGY_TERMS_CACHE,
});

/**
 * Cancels the graph's in-flight requests when its load is stopped (the
 * explorer unmounts or a newer load replaces it); finished entries stay cached.
 */
export const cancelOntologyGraphRequests = (queryClient: QueryClient) =>
  queryClient.cancelQueries({ queryKey: ONTOLOGY_GRAPH_QUERY_KEY });

/** Call after the graph is edited, so the next load reads the saved terms. */
export const invalidateOntologyGraph = (queryClient: QueryClient) =>
  queryClient.invalidateQueries({ queryKey: ONTOLOGY_GRAPH_QUERY_KEY });
