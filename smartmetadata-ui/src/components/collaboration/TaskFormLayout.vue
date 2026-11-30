<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
/**
 * Official TaskFormLayout: Create Task heading, breadcrumb trail,
 * details card with the form fields, Back + submit, and a sidebar
 * preview of the entity the task is about.
 */
import { computed } from 'vue';
import { useI18n } from 'vue-i18n';
import { useRouter } from 'vue-router';
import { Button, Card, Tag } from 'ant-design-vue';
import SmBreadcrumb, { type SmBreadcrumbItem } from '@/components/shared/SmBreadcrumb.vue';
import { getBreadCrumbList } from '@/utils/taskEntityFetch';
import { getEntityName } from '@/utils/dataContract';
import type { TaskEntityData } from '@/utils/taskField';

const props = defineProps<{
  entityData: TaskEntityData;
  entityType: string;
  isLoading: boolean;
  submitLabel: string;
  submitTestId: string;
}>();

const emit = defineEmits<{
  submit: [];
}>();

const { t } = useI18n();
const router = useRouter();

const createTaskLabel = computed(() => t('label.create-entity', { entity: t('label.task') }));

const breadcrumbs = computed<SmBreadcrumbItem[]>(() => [
  ...getBreadCrumbList(props.entityData, props.entityType).map((item) => ({
    label: item.label,
    to: item.to,
  })),
  { label: createTaskLabel.value },
]);
</script>

<template>
  <div class="task-form-layout">
    <div class="task-form-layout__header">
      <SmBreadcrumb :items="breadcrumbs" />
      <h1 class="task-form-layout__title" data-testid="form-title">{{ createTaskLabel }}</h1>
    </div>
    <div class="task-form-layout__grid">
      <form class="task-form-layout__form" data-testid="form-container" @submit.prevent="emit('submit')">
        <Card :title="t('label.task-entity', { entity: t('label.details') })">
          <div class="task-form-layout__fields">
            <slot />
          </div>
          <div class="task-form-layout__actions" data-testid="cta-buttons">
            <Button data-testid="cancel-btn" @click="router.back()">{{ t('label.back') }}</Button>
            <Button type="primary" html-type="submit" :loading="isLoading" :data-testid="submitTestId">
              {{ submitLabel }}
            </Button>
          </div>
        </Card>
      </form>
      <aside class="task-form-layout__aside">
        <Card data-testid="task-entity-preview">
          <div class="task-form-layout__preview-type">{{ entityType }}</div>
          <div class="task-form-layout__preview-name">{{ getEntityName(entityData) }}</div>
          <p v-if="entityData.description" class="task-form-layout__preview-desc">{{ entityData.description }}</p>
          <div v-if="entityData.tags?.length" class="task-form-layout__preview-tags">
            <Tag v-for="tag in entityData.tags" :key="tag.tagFQN">{{ tag.tagFQN }}</Tag>
          </div>
        </Card>
      </aside>
    </div>
  </div>
</template>

<style scoped>
.task-form-layout {
  width: 100%;
  max-width: 1280px;
  margin: 0 auto;
  display: flex;
  flex-direction: column;
  gap: 24px;
}
.task-form-layout__header {
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.task-form-layout__title {
  margin: 0;
  font-size: 18px;
  font-weight: 600;
}
.task-form-layout__grid {
  display: grid;
  grid-template-columns: minmax(0, 2fr) minmax(240px, 1fr);
  gap: 24px;
  align-items: start;
}
.task-form-layout__fields,
.task-form-layout__actions {
  display: flex;
  flex-direction: column;
  gap: 16px;
}
.task-form-layout__actions {
  flex-direction: row;
  justify-content: flex-end;
  margin-top: 16px;
}
.task-form-layout__preview-type {
  color: var(--sm-text-secondary);
  font-size: 12px;
  text-transform: uppercase;
}
.task-form-layout__preview-name {
  font-weight: 600;
  font-size: 16px;
  margin-top: 4px;
}
.task-form-layout__preview-desc {
  margin: 8px 0 0;
  color: var(--sm-text-secondary);
}
.task-form-layout__preview-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 12px;
}
@media (max-width: 992px) {
  .task-form-layout__grid {
    grid-template-columns: 1fr;
  }
}
</style>
