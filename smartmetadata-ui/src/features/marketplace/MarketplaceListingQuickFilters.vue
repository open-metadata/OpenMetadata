<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
/**
 * Official DomainListPage / DataProductListPage quick-filter bar:
 * useQuickFiltersWithComponent (ExploreQuickFilters + showSelectedCounts)
 * plus useFilterSelection badges and clear-all.
 * Reuses ExploreFilterChipField (the product ExploreQuickFilters chip).
 * Styles stay on this component; no global CSS override.
 */
import { computed, ref } from 'vue';
import { useI18n } from 'vue-i18n';
import { Button, Tag } from 'ant-design-vue';
import { CloseOutlined } from '@ant-design/icons-vue';
import ExploreFilterChipField, {
  type FilterChipOption,
} from '@/features/explore/ExploreFilterChipField.vue';
import { postExactAggregateFieldOptions, mapAggregateBuckets } from '@/api/search';
import type { ListingAggregationBucket, ListingFilterConfig } from '@/catalog/marketplaceListingFilters';
import { selectedFiltersFromConfigs } from '@/catalog/marketplaceListingFilters';

const props = defineProps<{
  configs: ListingFilterConfig[];
  modelValue: Record<string, string[]>;
  aggregations: Record<string, ListingAggregationBucket[]>;
  searchIndex: string;
  defaultQueryFilter?: string;
}>();

const emit = defineEmits<{
  'update:modelValue': [value: Record<string, string[]>];
  change: [value: Record<string, string[]>];
  clearAll: [];
}>();

const { t, te } = useI18n();
const optionOverrides = ref<Record<string, FilterChipOption[]>>({});
const searchingKey = ref<string | null>(null);

function fieldLabel(config: ListingFilterConfig): string {
  return te(config.label) ? t(config.label) : config.label;
}

function optionsFor(config: ListingFilterConfig): FilterChipOption[] {
  if (optionOverrides.value[config.key]) {
    return optionOverrides.value[config.key] ?? [];
  }
  return (props.aggregations[config.key] ?? []).map((bucket) => ({
    value: bucket.key,
    label: `${bucket.key} (${bucket.count})`,
  }));
}

const selected = computed(() => selectedFiltersFromConfigs(props.configs, props.modelValue));

function commit(next: Record<string, string[]>): void {
  emit('update:modelValue', next);
  emit('change', next);
}

function onChipChange(key: string, values: string[]): void {
  commit({ ...props.modelValue, [key]: values });
}

function onRemove(key: string): void {
  commit({ ...props.modelValue, [key]: [] });
}

function onClearAll(): void {
  const cleared: Record<string, string[]> = {};
  for (const config of props.configs) {
    cleared[config.key] = [];
  }
  commit(cleared);
  emit('clearAll');
}

async function loadOptions(key: string, text: string): Promise<void> {
  searchingKey.value = key;
  try {
    const payload = await postExactAggregateFieldOptions({
      index: props.searchIndex,
      fieldName: key,
      fieldValue: text || undefined,
      query: props.defaultQueryFilter,
      deleted: false,
    });
    const buckets = mapAggregateBuckets(payload, key);
    optionOverrides.value = {
      ...optionOverrides.value,
      [key]: buckets.map((bucket) => ({
        value: bucket.key,
        label: `${bucket.key} (${bucket.docCount})`,
      })),
    };
  } catch {
    // Keep page aggregations when the aggregate endpoint fails.
  } finally {
    if (searchingKey.value === key) {
      searchingKey.value = null;
    }
  }
}

function onOpen(key: string, open: boolean): void {
  if (open) {
    void loadOptions(key, '');
  }
}

function onSearch(key: string, text: string): void {
  void loadOptions(key, text);
}
</script>

<template>
  <div class="listing-filters" data-testid="listing-quick-filters">
    <div class="listing-filters__chips">
      <ExploreFilterChipField
        v-for="config in configs"
        :key="config.key"
        :data-testid="`listing-quick-filter-${config.key}`"
        :title="fieldLabel(config)"
        :options="optionsFor(config)"
        :value="modelValue[config.key] ?? []"
        :searching="searchingKey === config.key"
        @change="(values) => onChipChange(config.key, values)"
        @open="(open) => onOpen(config.key, open)"
        @search="(text) => onSearch(config.key, text)"
      />
    </div>
    <div v-if="selected.length" class="listing-filters__selection" data-testid="listing-filter-selection">
      <Tag
        v-for="item in selected"
        :key="item.key"
        closable
        :data-testid="`filter-chip-${item.key}`"
        @close="onRemove(item.key)"
      >
        <CloseOutlined style="display: none" />
        <span>{{ fieldLabel({ label: item.label, key: item.key }) }}: {{ item.values.join(', ') }}</span>
      </Tag>
      <Button type="link" data-testid="listing-clear-filters" @click="onClearAll">
        {{ t('label.clear-entity', { entity: t('label.all') }) }}
      </Button>
    </div>
  </div>
</template>

<style scoped>
.listing-filters {
  display: flex;
  flex-direction: column;
  gap: 8px;
  min-width: 0;
}
.listing-filters__chips {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 4px 0;
}
.listing-filters__selection {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}
</style>
