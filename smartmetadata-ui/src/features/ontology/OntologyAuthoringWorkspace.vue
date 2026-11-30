<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0 (the "License");
  you may not use this file except in compliance with the License.
  You may obtain a copy of the License at

      http://www.apache.org/licenses/LICENSE-2.0
-->
<script setup lang="ts">
import { computed } from 'vue';
import { listOntologyConcepts, listOntologyProperties } from '@/api/ontology';
import type { Ontology, OntologyConcept, OntologyProperty } from '@/types/ontology';
import { useEntityPermissions } from '@/composables/useEntityPermissions';
import OntologyConceptEditor from './OntologyConceptEditor.vue';
import OntologyDefinitionList from './OntologyDefinitionList.vue';
import OntologyPropertyEditor from './OntologyPropertyEditor.vue';

const props = defineProps<{
  ontology: Ontology;
  definitionType: 'concept' | 'property';
}>();

const emit = defineEmits<{
  'working-change': [];
}>();

const resource = computed(() =>
  props.definitionType === 'property' ? 'ontologyProperty' : 'ontologyConcept',
);
const { canCreate } = useEntityPermissions(resource, computed(() => ({ id: props.ontology.id })));

async function loadConcepts(params: { ontology?: string; limit?: number; after?: string; before?: string }) {
  return listOntologyConcepts({
    ontology: params.ontology ?? '',
    limit: params.limit,
    after: params.after,
  });
}

async function loadProperties(params: { ontology?: string; limit?: number; after?: string; before?: string }) {
  return listOntologyProperties({
    ontology: params.ontology ?? '',
    limit: params.limit,
    after: params.after,
  });
}
</script>

<template>
  <OntologyDefinitionList
    v-if="definitionType === 'concept'"
    :ontology="ontology"
    definition-type="concept"
    :can-create="canCreate"
    :load="loadConcepts"
    @working-change="emit('working-change')"
  >
    <template #default="{ definition, canEdit, onSaved }">
      <OntologyConceptEditor
        :key="definition?.id ?? 'new'"
        :ontology="ontology"
        :concept="definition as OntologyConcept | undefined"
        :can-edit="canEdit"
        @saved="onSaved"
      />
    </template>
  </OntologyDefinitionList>
  <OntologyDefinitionList
    v-else
    :ontology="ontology"
    definition-type="property"
    :can-create="canCreate"
    :load="loadProperties"
    @working-change="emit('working-change')"
  >
    <template #default="{ definition, canEdit, onSaved }">
      <OntologyPropertyEditor
        :key="definition?.id ?? 'new'"
        :ontology="ontology"
        :property="definition as OntologyProperty | undefined"
        :can-edit="canEdit"
        @saved="onSaved"
      />
    </template>
  </OntologyDefinitionList>
</template>
