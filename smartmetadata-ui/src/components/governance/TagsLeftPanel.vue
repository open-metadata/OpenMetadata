<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
/**
 * Official TagsPage left panel: Add Classification (Create
 * permission), a nav list of classifications, a Disabled badge when
 * the classification is disabled, and the termCount badge. There is
 * no DomainFilterChip here (official glossary has one; official tags
 * does not). Tier.* URLs still highlight the Tier classification.
 */
import { computed, nextTick, watch } from 'vue';
import { useI18n } from 'vue-i18n';
import { useRoute, useRouter } from 'vue-router';
import { Button } from 'ant-design-vue';
import { PlusOutlined } from '@ant-design/icons-vue';
import { entityLabel } from '@/features/crud/paging';
import type { Classification } from '@/types/governance';
import { selectedClassificationKey } from '@/composables/classificationTabs';

const props = defineProps<{
  classifications: Classification[];
  canCreate?: boolean;
  loading?: boolean;
}>();

const emit = defineEmits<{ addClassification: [] }>();

const { t } = useI18n();
const route = useRoute();
const router = useRouter();

const fqn = computed(() => (typeof route.params.fqn === 'string' ? route.params.fqn : ''));
const selectedKey = computed(() => selectedClassificationKey(fqn.value, props.classifications));

function hrefFor(item: Classification): string {
  const key = item.fullyQualifiedName || item.name;
  return `/tags/${encodeURIComponent(key)}`;
}

function itemKey(item: Classification): string {
  return item.fullyQualifiedName || item.name;
}

function onSelect(item: Classification): void {
  const key = itemKey(item);
  if (!key || key === selectedKey.value) {
    return;
  }
  void router.push({ name: 'classification-official', params: { fqn: key } });
}

watch(selectedKey, async () => {
  await nextTick();
  const active = document.querySelector<HTMLElement>('[data-testid="tags-left-panel"] [aria-current="page"]');
  active?.scrollIntoView({ block: 'nearest' });
});
</script>

<template>
  <div class="tags-left-panel" data-testid="tags-left-panel">
    <div v-if="canCreate" class="tags-left-panel__add">
      <Button
        block
        data-testid="add-classification"
        @click="emit('addClassification')"
      >
        <template #icon><PlusOutlined /></template>
        {{ t('label.add-entity', { entity: t('label.classification') }) }}
      </Button>
    </div>
    <nav :aria-label="t('label.classification-plural')" data-testid="classification-nav">
      <ul class="tags-left-panel__list" data-testid="data-summary-container">
        <li v-for="item in classifications" :key="item.id || itemKey(item)">
          <a
            :href="hrefFor(item)"
            class="tags-left-panel__item"
            :class="{ 'tags-left-panel__item--active': itemKey(item) === selectedKey }"
            :aria-current="itemKey(item) === selectedKey ? 'page' : undefined"
            data-testid="side-panel-classification"
            @click.prevent="onSelect(item)"
          >
            <span class="tags-left-panel__label">{{ entityLabel(item) }}</span>
            <span class="tags-left-panel__badges">
              <span v-if="item.disabled" class="tags-left-panel__badge" data-testid="disabled">
                {{ t('label.disabled') }}
              </span>
              <span class="tags-left-panel__badge" data-testid="filter-count">{{ item.termCount ?? 0 }}</span>
            </span>
          </a>
        </li>
      </ul>
    </nav>
  </div>
</template>

<style scoped>
.tags-left-panel {
  display: flex;
  flex-direction: column;
  gap: 16px;
  height: 100%;
}
.tags-left-panel__add {
  padding: 0 4px;
}
.tags-left-panel__list {
  list-style: none;
  margin: 0;
  padding: 0 4px;
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.tags-left-panel__item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 8px 10px;
  border-radius: var(--sm-border-radius);
  color: var(--sm-text-primary);
  text-decoration: none;
}
.tags-left-panel__item:hover,
.tags-left-panel__item--active {
  background: var(--sm-color-primary-bg);
  box-shadow: inset 3px 0 0 var(--sm-color-primary);
  color: var(--sm-color-primary);
}
.tags-left-panel__label {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.tags-left-panel__badges {
  display: flex;
  align-items: center;
  gap: 4px;
  flex-shrink: 0;
}
.tags-left-panel__badge {
  display: inline-flex;
  align-items: center;
  min-height: 18px;
  padding: 0 6px;
  border-radius: 999px;
  background: var(--sm-trigger-bg);
  color: var(--sm-text-secondary);
  font-size: 12px;
  line-height: 18px;
}
</style>
