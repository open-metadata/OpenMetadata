/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { type Ref, computed, ref, watch } from 'vue';
import { exportOntologyRelease, getOntologyRelease } from '@/api/ontologyRelease';
import { getOntologyState } from '@/api/ontologyEdit';
import type { OntologyRelease } from '@/types/ontology';
import type {
  OntologyReleaseExportFormat,
  OntologyReleaseExportOptions,
} from '@/types/ontologyPublication';

/**
 * Official useOntologyReleaseExport: load the active release, then preview
 * its export for the selected format/options.
 */
export function useOntologyReleaseExport(
  ontologyId: Ref<string>,
  format: Ref<OntologyReleaseExportFormat>,
  options: Ref<OntologyReleaseExportOptions>,
) {
  const release = ref<OntologyRelease | null>(null);
  const content = ref<string>();
  const isActiveReleaseLoading = ref(false);
  const isPreviewLoading = ref(false);
  const isError = ref(false);
  let request = 0;

  const load = async () => {
    const ticket = ++request;
    isError.value = false;
    isActiveReleaseLoading.value = true;
    isPreviewLoading.value = false;
    release.value = null;
    content.value = undefined;
    try {
      const state = await getOntologyState(ontologyId.value);
      if (ticket !== request) {
        return;
      }
      if (state.ontologyId && state.ontologyId !== ontologyId.value) {
        throw new Error('Ontology state owner does not match');
      }
      if (!state.activeReleaseId) {
        isActiveReleaseLoading.value = false;
        return;
      }
      const next = await getOntologyRelease(state.activeReleaseId);
      if (ticket !== request) {
        return;
      }
      if (next.ontology && next.ontology.id && next.ontology.id !== ontologyId.value) {
        throw new Error('Ontology release identity does not match the scope');
      }
      release.value = next;
      isActiveReleaseLoading.value = false;
      isPreviewLoading.value = true;
      const preview = await exportOntologyRelease(next.id, format.value, options.value);
      if (ticket !== request) {
        return;
      }
      content.value = preview;
      isPreviewLoading.value = false;
    } catch {
      if (ticket !== request) {
        return;
      }
      isError.value = true;
      isActiveReleaseLoading.value = false;
      isPreviewLoading.value = false;
    }
  };

  watch([ontologyId, format, options], () => {
    void load();
  }, { immediate: true, deep: true });

  return {
    content: computed(() => content.value),
    isActiveReleaseLoading: computed(() => isActiveReleaseLoading.value),
    isError: computed(() => isError.value),
    isPreviewLoading: computed(() => isPreviewLoading.value),
    release: computed(() => release.value),
    retry: () => {
      void load();
    },
  };
}
