<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0 (the "License");
  you may not use this file except in compliance with the License.
  You may obtain a copy of the License at

      http://www.apache.org/licenses/LICENSE-2.0
-->
<script setup lang="ts" generic="T extends { id: string; name?: string; displayName?: string; description?: string; version?: number; deleted?: boolean; conceptType?: string; kind?: string; axiomType?: string }">
import { computed, ref, watch } from 'vue';
import { useI18n } from 'vue-i18n';
import { Alert, Button, Table, Typography } from 'ant-design-vue';
import DeleteEntityModal from '@/features/crud/DeleteEntityModal.vue';
import { apiRequest } from '@/api/client';
import type { DeleteType } from '@/ingestion/serviceDelete';
import type { Ontology } from '@/types/ontology';
import { useEntityPermissions } from '@/composables/useEntityPermissions';

function officialDeleteDefinition(
  resource: 'ontologyConcept' | 'ontologyProperty' | 'ontologyAxiom',
  id: string,
  hardDelete: boolean,
): Promise<unknown> {
  const path =
    resource === 'ontologyConcept'
      ? '/v1/ontologyConcepts'
      : resource === 'ontologyProperty'
        ? '/v1/ontologyProperties'
        : '/v1/ontologyAxioms';
  return apiRequest(`${path}/${encodeURIComponent(id)}`, {
    method: 'DELETE',
    query: { hardDelete, recursive: false },
  });
}

const props = defineProps<{
  ontology: Ontology;
  canCreate: boolean;
  definitionType: 'concept' | 'property' | 'axiom';
  load: (params: {
    ontology?: string;
    ontologyId?: string;
    limit?: number;
    fields?: string;
    after?: string;
    before?: string;
  }) => Promise<{ data: T[]; after?: string; before?: string }>;
}>();

const emit = defineEmits<{
  'working-change': [];
}>();

const { t } = useI18n();
const labelKey = computed(() => (props.definitionType === 'axiom' ? 'constraint' : props.definitionType));
const entityLabel = computed(() => t(`label.${labelKey.value}`));
const pluralLabel = computed(() => t(`label.${labelKey.value}-plural`));

const items = ref<T[]>([]);
const after = ref<string | undefined>();
const before = ref<string | undefined>();
const pagination = ref<{ after?: string; before?: string }>({});
const loading = ref(false);
const errorMessage = ref('');
const selected = ref<T | 'new' | undefined>();
const pendingDelete = ref<T | undefined>();
const deleting = ref(false);
const definition = computed(() => (selected.value === 'new' ? undefined : selected.value));
const definitionId = computed(() => definition.value?.id ?? '');
const resource = computed(() =>
  props.definitionType === 'concept'
    ? 'ontologyConcept'
    : props.definitionType === 'property'
      ? 'ontologyProperty'
      : 'ontologyAxiom',
);
const { canEditAll, canDelete, isLoading: permissionLoading, hasViewAccess } = useEntityPermissions(
  resource,
  computed(() => ({ id: definitionId.value })),
  { enabled: computed(() => Boolean(definition.value)) },
);
const listPermissions = useEntityPermissions(resource, computed(() => ({ id: props.ontology.id })));
const canDeleteRow = computed(() => listPermissions.canDelete.value);
const canEditSelected = computed(() => (selected.value === 'new' ? props.canCreate : canEditAll.value));

const columns = computed(() => [
  { title: t('label.name'), key: 'name', dataIndex: 'name' },
  { title: t('label.type'), key: 'type', dataIndex: 'type' },
  { title: t('label.description'), key: 'description', dataIndex: 'description' },
  { title: t('label.delete'), key: 'delete', dataIndex: 'delete' },
]);

async function loadPage(): Promise<void> {
  loading.value = true;
  errorMessage.value = '';
  try {
    const ontologyKey = props.ontology.fullyQualifiedName || props.ontology.name || props.ontology.id;
    const page = await props.load({
      ontology: ontologyKey,
      ontologyId: props.ontology.id || ontologyKey,
      limit: 25,
      fields: 'owners',
      ...pagination.value,
    });
    items.value = page.data;
    after.value = page.after;
    before.value = page.before;
  } catch (error) {
    errorMessage.value =
      error instanceof Error ? error.message : t('server.entity-fetch-error', { entity: pluralLabel.value });
    items.value = [];
  } finally {
    loading.value = false;
  }
}

watch(
  () => [props.ontology.id, props.definitionType, pagination.value.after, pagination.value.before],
  () => {
    void loadPage();
  },
  { immediate: true },
);

function selectItem(item: T | 'new'): void {
  selected.value = item;
}

function onSaved(saved: T): void {
  selected.value = saved;
  void loadPage();
  emit('working-change');
}

function entityName(item: T): string {
  return item.displayName || item.name || item.id;
}

function definitionKind(item: T): string | undefined {
  return item.conceptType || item.kind || item.axiomType;
}

function openDelete(item: T): void {
  pendingDelete.value = item;
}

async function confirmDelete(deleteType: DeleteType): Promise<void> {
  const item = pendingDelete.value;
  if (!item) {
    return;
  }
  deleting.value = true;
  try {
    await officialDeleteDefinition(resource.value, item.id, deleteType === 'hard-delete');
    if (definition.value?.id === item.id) {
      selected.value = undefined;
    }
    pendingDelete.value = undefined;
    await loadPage();
    emit('working-change');
  } finally {
    deleting.value = false;
  }
}

defineExpose({ onSaved, selectItem, definition, canEditSelected, selected, reload: loadPage });
</script>

<template>
  <div class="ontology-definition-list" :data-testid="`ontology-definition-list-${definitionType}`">
    <div class="ontology-definition-list__header">
      <Typography.Title :level="4">{{ pluralLabel }}</Typography.Title>
      <Button
        v-if="canCreate"
        :data-testid="`ontology-add-${definitionType}`"
        @click="selectItem('new')"
      >
        {{ t('label.add-entity', { entity: entityLabel }) }}
      </Button>
    </div>
    <Typography.Text v-if="loading" role="status">{{ t('label.loading') }}</Typography.Text>
    <Alert v-else-if="errorMessage" type="error">
      <div>
        {{ errorMessage }}
        <Button size="small" @click="loadPage">{{ t('label.retry') }}</Button>
      </div>
    </Alert>
    <Table
      v-else
      row-key="id"
      size="small"
      :columns="columns"
      :data-source="items"
      :pagination="false"
    >
      <template #bodyCell="{ column, record }">
        <template v-if="column.key === 'name'">
          <Button type="link" @click="selectItem(record as T)">{{ entityName(record as T) }}</Button>
        </template>
        <template v-else-if="column.key === 'type'">
          {{ definitionKind(record as T) }}
        </template>
        <template v-else-if="column.key === 'description'">
          {{ (record as T).description }}
        </template>
        <template v-else-if="column.key === 'delete'">
          <Button
            v-if="canDeleteRow"
            type="link"
            :aria-label="t('label.delete')"
            @click="openDelete(record as T)"
          >
            {{ t('label.delete') }}
          </Button>
        </template>
      </template>
    </Table>
    <div class="ontology-definition-list__pager">
      <Button size="small" :disabled="loading || !before" @click="pagination = { before }">
        {{ t('label.previous') }}
      </Button>
      <Button size="small" :disabled="loading || !after" @click="pagination = { after }">
        {{ t('label.next') }}
      </Button>
    </div>
    <div v-if="selected" class="ontology-definition-list__editor">
      <Typography.Text v-if="definition && permissionLoading" role="status">{{ t('label.loading') }}</Typography.Text>
      <Alert v-else-if="definition && hasViewAccess === false" type="error">
        {{ t('server.entity-fetch-error', { entity: entityLabel }) }}
      </Alert>
      <slot v-else :definition="definition" :can-edit="canEditSelected" :on-saved="onSaved" />
    </div>
    <DeleteEntityModal
      :open="Boolean(pendingDelete)"
      :entity-name="pendingDelete ? entityName(pendingDelete) : ''"
      :entity-type-label="entityLabel"
      :allow-soft-delete="true"
      :loading="deleting"
      @cancel="pendingDelete = undefined"
      @confirm="confirmDelete"
    />
  </div>
</template>

<style scoped>
.ontology-definition-list {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.ontology-definition-list__header {
  display: flex;
  align-items: center;
  gap: 12px;
}

.ontology-definition-list__header :deep(.ant-typography) {
  margin: 0;
}

.ontology-definition-list__pager {
  display: flex;
  gap: 8px;
}
</style>
