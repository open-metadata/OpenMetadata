<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { useI18n } from 'vue-i18n';
import { Button, Modal, Typography } from 'ant-design-vue';
import { useEntityPermissions } from '@/composables/useEntityPermissions';
import type { Ontology } from '@/types/ontology';
import OntologyReleasePanel from './OntologyReleasePanel.vue';
import { getEntityName, type PublicationTab } from './ontologyPublication';

const props = defineProps<{
  canEdit: boolean;
  ontology?: Ontology;
  ontologies?: Ontology[];
  initialOntology?: Ontology;
  initialTab?: PublicationTab;
}>();

const emit = defineEmits<{
  close: [];
  openTask: [taskId: string];
  published: [];
}>();

const { t } = useI18n();
const activeTab = ref<PublicationTab>(props.initialTab ?? 'changes');
const selectedOwner = ref<Ontology | undefined>(props.initialOntology);
const owner = computed(() => props.ontology ?? selectedOwner.value);
const { canEditAll } = useEntityPermissions(
  'ontology',
  computed(() => ({ id: owner.value?.id ?? '' })),
  { enabled: computed(() => !props.ontology && Boolean(owner.value)) },
);
const canEditOwner = computed(() => (props.ontology ? props.canEdit : canEditAll.value));

watch(
  () => props.initialTab,
  (tab) => {
    if (tab) {
      activeTab.value = tab;
    }
  },
);

function onClose(): void {
  emit('close');
}

function selectOwner(item: Ontology): void {
  selectedOwner.value = item;
}

function changeOntology(): void {
  selectedOwner.value = undefined;
}

function onOpenTask(taskId: string): void {
  emit('openTask', taskId);
}
</script>

<template>
  <Modal
    open
    :footer="null"
    :width="820"
    destroy-on-close
    data-testid="ontology-publication-modal-wrap"
    :body-style="{ padding: '0' }"
    @cancel="onClose"
  >
    <div class="ontology-publication-modal" data-testid="ontology-publication-modal">
      <div class="ontology-publication-modal__header">
        <div class="ontology-publication-modal__titles">
          <Typography.Title :level="4" id="ontology-publication-title">
            {{ t('label.review-publish') }}
          </Typography.Title>
          <Typography.Text type="secondary">
            {{ owner ? getEntityName(owner) : t('label.select-entity', { entity: t('label.ontology') }) }}
          </Typography.Text>
        </div>
        <div
          v-if="owner"
          class="ontology-publication-modal__tabs"
          role="tablist"
          :aria-label="t('label.review-publish')"
        >
          <button
            type="button"
            role="tab"
            data-testid="ontology-publication-tab-changes"
            :aria-selected="activeTab === 'changes' ? 'true' : 'false'"
            :class="{ 'is-active': activeTab === 'changes' }"
            @click="activeTab = 'changes'"
          >
            {{ t('label.change-plural') }}
          </button>
          <button
            type="button"
            role="tab"
            data-testid="ontology-publication-tab-releases"
            :aria-selected="activeTab === 'releases' ? 'true' : 'false'"
            :class="{ 'is-active': activeTab === 'releases' }"
            @click="activeTab = 'releases'"
          >
            {{ t('label.release-plural') }}
          </button>
        </div>
        <Button type="text" data-testid="ontology-publication-close" :aria-label="t('label.close')" @click="onClose">
          {{ t('label.close') }}
        </Button>
      </div>
      <div class="ontology-publication-modal__body">
        <template v-if="owner">
          <Button v-if="!ontology" type="link" size="small" @click="changeOntology">
            {{ t('label.change-ontology') }}
          </Button>
          <OntologyReleasePanel
            :key="owner.id"
            :can-edit="canEditOwner"
            :ontology="owner"
            :view="activeTab"
            @open-task="onOpenTask"
            @published="emit('published')"
          />
        </template>
        <div v-else class="ontology-publication-modal__picker" data-testid="ontology-publication-picker">
          <Typography.Text v-if="!ontologies?.length">{{ t('message.no-data-available') }}</Typography.Text>
          <Button
            v-for="item in ontologies"
            :key="item.id"
            block
            :data-testid="`ontology-publication-select-${item.id}`"
            @click="selectOwner(item)"
          >
            {{ getEntityName(item) }}
          </Button>
        </div>
      </div>
    </div>
  </Modal>
</template>

<style scoped>
.ontology-publication-modal {
  display: flex;
  max-height: 88vh;
  flex-direction: column;
  overflow: hidden;
  font-family: inherit;
}

.ontology-publication-modal__header {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 16px 20px;
  border-bottom: 1px solid var(--sm-border-secondary);
}

.ontology-publication-modal__titles {
  display: flex;
  min-width: 0;
  flex: 1;
  flex-direction: column;
}

.ontology-publication-modal__titles :deep(.ant-typography) {
  margin: 0;
}

.ontology-publication-modal__tabs {
  display: flex;
  gap: 4px;
}

.ontology-publication-modal__tabs button {
  border: 1px solid var(--sm-border-color);
  background: var(--sm-bg-container);
  color: var(--sm-text-primary);
  border-radius: var(--sm-border-radius);
  padding: 4px 10px;
  cursor: pointer;
}

.ontology-publication-modal__tabs button.is-active {
  border-color: var(--sm-color-primary);
  color: var(--sm-color-primary);
}

.ontology-publication-modal__body {
  min-height: 0;
  flex: 1;
  overflow: auto;
  padding: 20px;
}

.ontology-publication-modal__picker {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
</style>
