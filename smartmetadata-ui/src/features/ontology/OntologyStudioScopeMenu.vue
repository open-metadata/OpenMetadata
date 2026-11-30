<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<!-- Vue port of official OntologyStudioScopeMenu.tsx (classic dropdown). -->
<script setup lang="ts">
import { computed } from 'vue';
import { useI18n } from 'vue-i18n';
import { Button, Dropdown, Menu } from 'ant-design-vue';
import { DownOutlined } from '@ant-design/icons-vue';
import type { Ontology } from '@/types/ontology';
import type { Glossary } from '@/types/governance';
import { entityLabel } from '@/features/crud/paging';

export type OntologyStudioScope =
  | { kind: 'allOntologies' }
  | { kind: 'ontology'; ontologyId: string }
  | { kind: 'glossaries'; glossaryId?: string };

const props = defineProps<{
  scope: OntologyStudioScope;
  label: string;
  ontologies: Ontology[];
  glossaries: Glossary[];
  isLoading?: boolean;
  isError?: boolean;
  canCreate?: boolean;
  canEdit?: boolean;
}>();

const emit = defineEmits<{
  scopeChange: [scope: OntologyStudioScope];
  createOntology: [];
  editOntology: [];
  retry: [];
  openChange: [open: boolean];
}>();

const { t } = useI18n();

const allOntologiesLabel = computed(() =>
  t('label.all-entity', { entity: t('label.ontology-plural').toLocaleLowerCase() }),
);
const newOntologyLabel = computed(() =>
  t('label.new-entity', { entity: t('label.ontology') }),
);
const editOntologyLabel = computed(() =>
  t('label.edit-entity', { entity: t('label.ontology') }),
);

function onMenuClick({ key }: { key: string | number }): void {
  const value = String(key);
  if (value === 'ontology-create') {
    emit('createOntology');
    return;
  }
  if (value === 'ontology-edit-ontology') {
    emit('editOntology');
    return;
  }
  if (value === 'ontology-scope-retry') {
    emit('retry');
    return;
  }
  if (value === 'ontology:all') {
    emit('scopeChange', { kind: 'allOntologies' });
    return;
  }
  if (value === 'glossary:all') {
    emit('scopeChange', { kind: 'glossaries' });
    return;
  }
  if (value.startsWith('ontology:')) {
    emit('scopeChange', { kind: 'ontology', ontologyId: value.slice('ontology:'.length) });
    return;
  }
  if (value.startsWith('glossary:')) {
    emit('scopeChange', { kind: 'glossaries', glossaryId: value.slice('glossary:'.length) });
  }
}
</script>

<template>
  <Dropdown
    :trigger="['click']"
    :get-popup-container="(node: HTMLElement) => node.parentElement || document.body"
    @open-change="(open: boolean) => emit('openChange', open)"
  >
    <Button data-testid="ontology-scope-menu-trigger" class="ontology-scope-menu-trigger">
      <span class="ontology-scope-menu-trigger__label">{{ label }}</span>
      <DownOutlined />
    </Button>
    <template #overlay>
      <Menu @click="onMenuClick">
        <Menu.Item v-if="isLoading" key="loading" disabled>
          {{ t('label.loading') }}
        </Menu.Item>
        <template v-else-if="isError">
          <Menu.Item key="error" disabled>
            {{ t('message.temporary-error-try-reloading') }}
          </Menu.Item>
          <Menu.Item key="ontology-scope-retry">
            {{ t('label.retry') }}
          </Menu.Item>
        </template>
        <template v-else>
          <Menu.ItemGroup :title="t('label.ontology-plural')">
            <Menu.Item key="ontology:all" data-testid="ontology-scope-all-ontologies">
              {{ allOntologiesLabel }}
            </Menu.Item>
            <Menu.Item
              v-for="ontology in ontologies"
              :key="`ontology:${ontology.id}`"
              :data-testid="`ontology-scope-${ontology.id}`"
            >
              {{ entityLabel(ontology) }}
            </Menu.Item>
            <Menu.Item
              v-if="canCreate"
              key="ontology-create"
              data-testid="ontology-create"
            >
              {{ newOntologyLabel }}
            </Menu.Item>
            <Menu.Item
              v-if="canEdit"
              key="ontology-edit-ontology"
              data-testid="ontology-edit-ontology"
            >
              {{ editOntologyLabel }}
            </Menu.Item>
          </Menu.ItemGroup>
          <Menu.ItemGroup :title="t('label.glossary-plural')">
            <Menu.Item key="glossary:all" data-testid="ontology-scope-all-glossaries">
              {{ t('label.all-glossaries') }}
            </Menu.Item>
            <Menu.Item
              v-for="glossary in glossaries"
              :key="`glossary:${glossary.id}`"
              :data-testid="glossary.id"
            >
              {{ entityLabel(glossary) }}
            </Menu.Item>
          </Menu.ItemGroup>
        </template>
      </Menu>
    </template>
  </Dropdown>
</template>

<style scoped>
.ontology-scope-menu-trigger {
  max-width: 260px;
}
.ontology-scope-menu-trigger__label {
  display: inline-block;
  max-width: 200px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  vertical-align: bottom;
  margin-right: 6px;
}
</style>
