<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0 (the "License");
  you may not use this file except in compliance with the License.
  You may obtain a copy of the License at

      http://www.apache.org/licenses/LICENSE-2.0
-->
<script setup lang="ts">
import { computed } from 'vue';
import { listOntologyAxioms } from '@/api/ontology';
import type { Ontology, OntologyAxiom } from '@/types/ontology';
import { useEntityPermissions } from '@/composables/useEntityPermissions';
import OntologyAxiomEditor from './OntologyAxiomEditor.vue';
import OntologyDefinitionList from './OntologyDefinitionList.vue';

const props = defineProps<{
  ontology: Ontology;
}>();

const emit = defineEmits<{
  'working-change': [];
}>();

const { canCreate } = useEntityPermissions(
  computed(() => 'ontologyAxiom'),
  computed(() => ({ id: props.ontology.id })),
);

async function loadAxioms(params: { ontologyId?: string; ontology?: string; limit?: number; after?: string }) {
  return listOntologyAxioms({
    ontologyId: params.ontologyId || params.ontology || props.ontology.id,
    limit: params.limit,
    after: params.after,
  });
}
</script>

<template>
  <OntologyDefinitionList
    :ontology="ontology"
    definition-type="axiom"
    :can-create="canCreate"
    :load="loadAxioms"
    @working-change="emit('working-change')"
  >
    <template #default="{ definition, canEdit, onSaved }">
      <OntologyAxiomEditor
        :key="definition?.id ?? 'new'"
        :ontology="ontology"
        :axiom="definition as OntologyAxiom | undefined"
        :can-edit="canEdit"
        @saved="onSaved"
      />
    </template>
  </OntologyDefinitionList>
</template>
