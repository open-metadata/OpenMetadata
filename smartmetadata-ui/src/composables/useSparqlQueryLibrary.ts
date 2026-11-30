/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

/**
 * Official useSparqlQueryLibrary, Vue idiom. Product already stores
 * saved queries and templates on the official server APIs; the official
 * legacy localStorage migration has no product counterpart to migrate
 * from (same recorded gap as SparqlQueryConsole).
 */
import { onBeforeUnmount, onMounted, ref } from 'vue';
import { message } from 'ant-design-vue';
import {
  getSavedSparqlQueries,
  getSparqlQueryTemplates,
  replaceSavedSparqlQueries,
  replaceSparqlQueryTemplates,
  type SavedSparqlQuery,
} from '@/api/sparql';

function upsertQuery(queries: SavedSparqlQuery[], nextQuery: SavedSparqlQuery): SavedSparqlQuery[] {
  return queries.some((query) => query.id === nextQuery.id)
    ? queries.map((query) => (query.id === nextQuery.id ? nextQuery : query))
    : [...queries, nextQuery];
}

export function useSparqlQueryLibrary() {
  const isLoading = ref(true);
  const loadStatus = ref<'loading' | 'ready' | 'error'>('loading');
  const savedQueries = ref<SavedSparqlQuery[]>([]);
  const queryTemplates = ref<SavedSparqlQuery[]>([]);
  let mounted = true;

  onMounted(() => {
    void (async () => {
      loadStatus.value = 'loading';
      isLoading.value = true;
      try {
        const [nextSaved, nextTemplates] = await Promise.all([
          getSavedSparqlQueries(),
          getSparqlQueryTemplates(),
        ]);
        if (!mounted) {
          return;
        }
        savedQueries.value = nextSaved;
        queryTemplates.value = nextTemplates;
        loadStatus.value = 'ready';
      } catch {
        if (!mounted) {
          return;
        }
        loadStatus.value = 'error';
      } finally {
        if (mounted) {
          isLoading.value = false;
        }
      }
    })();
  });

  onBeforeUnmount(() => {
    mounted = false;
  });

  async function upsertSavedQuery(nextQuery: SavedSparqlQuery): Promise<boolean> {
    try {
      savedQueries.value = await replaceSavedSparqlQueries(upsertQuery(savedQueries.value, nextQuery));
      return true;
    } catch (error) {
      message.error(error instanceof Error ? error.message : 'Failed to save query');
      return false;
    }
  }

  async function deleteSavedQuery(id: string): Promise<boolean> {
    try {
      savedQueries.value = await replaceSavedSparqlQueries(savedQueries.value.filter((query) => query.id !== id));
      return true;
    } catch (error) {
      message.error(error instanceof Error ? error.message : 'Failed to delete query');
      return false;
    }
  }

  async function upsertQueryTemplate(nextQuery: SavedSparqlQuery): Promise<boolean> {
    try {
      queryTemplates.value = await replaceSparqlQueryTemplates(upsertQuery(queryTemplates.value, nextQuery));
      return true;
    } catch (error) {
      message.error(error instanceof Error ? error.message : 'Failed to save template');
      return false;
    }
  }

  async function deleteQueryTemplate(id: string): Promise<boolean> {
    try {
      queryTemplates.value = await replaceSparqlQueryTemplates(
        queryTemplates.value.filter((query) => query.id !== id),
      );
      return true;
    } catch (error) {
      message.error(error instanceof Error ? error.message : 'Failed to delete template');
      return false;
    }
  }

  return {
    isLoading,
    loadStatus,
    savedQueries,
    queryTemplates,
    upsertSavedQuery,
    deleteSavedQuery,
    upsertQueryTemplate,
    deleteQueryTemplate,
  };
}
