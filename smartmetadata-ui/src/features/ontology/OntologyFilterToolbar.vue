<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<!-- Vue port of official OntologyExplorer/FilterToolbar.tsx. -->
<script setup lang="ts">
import { useI18n } from 'vue-i18n';
import { Button, Select, Switch, Typography } from 'ant-design-vue';

import type { GraphViewMode } from './glossaryExplorerGraph';

const props = defineProps<{
  viewMode: GraphViewMode;
  viewModeDisabled?: boolean;
  isLoading?: boolean;
  isLoadingMore?: boolean;
  hasMoreTerms?: boolean;
  loadedTermCount?: number;
  totalTermCount?: number;
  isolatedOnly?: boolean;
  glossaryOptions: { value: string; label: string }[];
  relationOptions: { value: string; label: string }[];
  selectedGlossaryIds: string[];
  selectedRelationTypes: string[];
}>();

const emit = defineEmits<{
  'update:viewMode': [mode: GraphViewMode];
  'update:isolatedOnly': [value: boolean];
  'update:selectedGlossaryIds': [ids: string[]];
  'update:selectedRelationTypes': [types: string[]];
  loadMore: [];
  clearAll: [];
}>();

const { t } = useI18n();
const viewModes: { value: GraphViewMode; labelKey: string }[] = [
  { value: 'overview', labelKey: 'label.overview' },
  { value: 'hierarchy', labelKey: 'label.hierarchy' },
  { value: 'crossGlossary', labelKey: 'label.cross-glossary' },
];
</script>

<template>
  <div class="ontology-filter-toolbar">
    <div class="ontology-filter-toolbar__mode">
      <Typography.Text type="secondary">{{ t('label.view-mode') }}:</Typography.Text>
      <Select
        :value="viewMode"
        data-testid="view-mode-select"
        style="width: 144px"
        :disabled="viewModeDisabled || isLoading"
        @change="(value: GraphViewMode) => emit('update:viewMode', value)"
      >
        <Select.Option v-for="mode in viewModes" :key="mode.value" :value="mode.value">
          {{ t(mode.labelKey) }}
        </Select.Option>
      </Select>
    </div>
    <div data-testid="glossary-filter-section" class="ontology-filter-toolbar__filter">
      <Select
        mode="multiple"
        :value="selectedGlossaryIds"
        :placeholder="t('label.glossary-plural')"
        :options="glossaryOptions"
        allow-clear
        data-testid="search-dropdown-glossaryIds"
        style="min-width: 160px"
        @change="(ids: string[]) => emit('update:selectedGlossaryIds', ids)"
      />
    </div>
    <div data-testid="relation-type-filter-section" class="ontology-filter-toolbar__filter">
      <Select
        mode="multiple"
        :value="selectedRelationTypes"
        :placeholder="t('label.relationship-type')"
        :options="relationOptions"
        allow-clear
        data-testid="search-dropdown-relationTypes"
        style="min-width: 160px"
        @change="(types: string[]) => emit('update:selectedRelationTypes', types)"
      />
    </div>
    <div class="ontology-filter-toolbar__isolated">
      <Switch
        :checked="isolatedOnly"
        data-testid="ontology-isolated-toggle"
        @change="(checked: boolean) => emit('update:isolatedOnly', checked)"
      />
      <Typography.Text>{{ t('label.isolated') }}</Typography.Text>
    </div>
    <Button
      v-if="hasMoreTerms"
      data-testid="ontology-load-more-btn"
      :loading="isLoadingMore"
      @click="emit('loadMore')"
    >
      {{
        loadedTermCount != null && totalTermCount != null
          ? `${t('label.load-more')} (${t('label.loaded-x-of-y-entity', {
              loaded: loadedTermCount,
              total: totalTermCount,
              entity: t('label.term-plural'),
            })})`
          : t('label.load-more')
      }}
    </Button>
    <Button data-testid="ontology-clear-all-btn" @click="emit('clearAll')">
      {{ t('label.clear-entity', { entity: t('label.all-lowercase') }) }}
    </Button>
  </div>
</template>

<style scoped>
.ontology-filter-toolbar {
  display: flex;
  flex-shrink: 0;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;
  padding: 8px 16px;
  border-bottom: 1px solid var(--sm-border-secondary);
  background: var(--sm-bg-container);
}
.ontology-filter-toolbar__mode,
.ontology-filter-toolbar__filter,
.ontology-filter-toolbar__isolated {
  display: flex;
  align-items: center;
  gap: 8px;
}
</style>
