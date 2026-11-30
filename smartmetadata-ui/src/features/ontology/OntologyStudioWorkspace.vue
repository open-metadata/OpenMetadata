<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0 (the "License");
  you may not use this file except in compliance with the License.
  You may obtain a copy of the License at

      http://www.apache.org/licenses/LICENSE-2.0
-->
<script setup lang="ts">
import { ref } from 'vue';
import { useI18n } from 'vue-i18n';
import { Tabs } from 'ant-design-vue';
import type { Ontology } from '@/types/ontology';
import { useEntityPermissions } from '@/composables/useEntityPermissions';
import OntologyAuthoringWorkspace from './OntologyAuthoringWorkspace.vue';
import OntologyAxiomWorkspace from './OntologyAxiomWorkspace.vue';
import OntologyCreateForm from './OntologyCreateForm.vue';

const props = defineProps<{
  ontology: Ontology;
}>();

const emit = defineEmits<{
  'working-change': [];
  saved: [ontology: Ontology];
}>();

const { t } = useI18n();
const activeKey = ref('concept');
const { canEditAll } = useEntityPermissions(
  'ontology',
  { id: props.ontology.id, fullyQualifiedName: props.ontology.fullyQualifiedName },
);

function onWorkingChange(): void {
  emit('working-change');
}

function onOntologySaved(saved: Ontology): void {
  emit('saved', saved);
  emit('working-change');
}
</script>

<template>
  <div class="ontology-studio-workspace" data-testid="ontology-studio-workspace">
    <Tabs v-model:activeKey="activeKey">
      <Tabs.TabPane key="concept" :tab="t('label.concept-plural')">
        <OntologyAuthoringWorkspace
          :ontology="ontology"
          definition-type="concept"
          @working-change="onWorkingChange"
        />
      </Tabs.TabPane>
      <Tabs.TabPane key="property" :tab="t('label.property-plural')">
        <OntologyAuthoringWorkspace
          :ontology="ontology"
          definition-type="property"
          @working-change="onWorkingChange"
        />
      </Tabs.TabPane>
      <Tabs.TabPane key="axiom" :tab="t('label.constraint-plural')">
        <OntologyAxiomWorkspace :ontology="ontology" @working-change="onWorkingChange" />
      </Tabs.TabPane>
      <Tabs.TabPane key="settings" :tab="t('label.setting-plural')">
        <OntologyCreateForm :ontology="ontology" :can-edit="canEditAll" @saved="onOntologySaved" />
      </Tabs.TabPane>
    </Tabs>
  </div>
</template>

<style scoped>
.ontology-studio-workspace {
  padding: 16px 18px;
}
</style>
