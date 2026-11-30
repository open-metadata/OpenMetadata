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
 * Official useOntologyAiCapability: GET /v1/rdf/status via fetchRdfConfig.
 * AI tab is shown only when status.aiEnabled is true; query tab stays
 * visible and shows the official RDF-disabled notice when RDF is off.
 * Fail-closed: a fetch error leaves both flags false.
 */
import { onMounted, onBeforeUnmount, ref } from 'vue';
import { fetchRdfConfig } from '@/api/sparql';

export function useOntologyAiCapability() {
  const isEnabled = ref(false);
  const isRdfEnabled = ref(false);
  const isLoading = ref(true);
  let mounted = true;

  onMounted(() => {
    void fetchRdfConfig()
      .then((status) => {
        if (!mounted) {
          return;
        }
        isEnabled.value = status.aiEnabled === true;
        isRdfEnabled.value = status.enabled === true;
        isLoading.value = false;
      })
      .catch(() => {
        if (!mounted) {
          return;
        }
        isEnabled.value = false;
        isRdfEnabled.value = false;
        isLoading.value = false;
      });
  });

  onBeforeUnmount(() => {
    mounted = false;
  });

  return { isEnabled, isRdfEnabled, isLoading };
}
