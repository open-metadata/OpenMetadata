<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
import { computed, h, ref } from 'vue';
import { useI18n } from 'vue-i18n';
import { useRouter } from 'vue-router';
import { Button, Segmented, Typography, message } from 'ant-design-vue';
import { AppstoreOutlined, PlusOutlined, TableOutlined } from '@ant-design/icons-vue';
import { deleteDataProduct } from '@/api/dataProducts';
import NoDataPlaceholder from '@/components/shared/NoDataPlaceholder.vue';
import NoSearchResultsPlaceholder from '@/components/shared/NoSearchResultsPlaceholder.vue';
import { usePersonaViewMode } from '@/composables/usePersonaViewMode';
import EntityCardGrid, { type EntityCardItem } from '@/features/crud/EntityCardGrid.vue';
import { confirmDelete } from '@/features/crud/confirmDelete';
import EntityListShell from '@/features/crud/EntityListShell.vue';
import { entityLabel, joinRefNames } from '@/features/crud/paging';
import type { EntityListColumn } from '@/features/crud/types';
import DataProductCreateDrawer from '@/features/marketplace/DataProductCreateDrawer.vue';
import MarketplaceListingQuickFilters from '@/features/marketplace/MarketplaceListingQuickFilters.vue';
import { useMarketplaceListing } from '@/features/marketplace/useMarketplaceListing';
import {
  DATAPRODUCT_DEFAULT_QUICK_FILTERS,
  DATAPRODUCT_FILTERS,
} from '@/catalog/marketplaceListingFilters';
import { usePermissionStore } from '@/stores/permissions';
import type { SearchHit } from '@/types/api';
import type { DataProduct } from '@/types/governance';
import type { PageViewMode } from '@/types/persona';

const { t } = useI18n();
const router = useRouter();
const permissionStore = usePermissionStore();
const createOpen = ref(false);
const selectedKeys = ref<string[]>([]);
const bulkDeleting = ref(false);
const resourceOps = ref<Record<string, boolean>>({});
const canCreate = computed(() => permissionStore.isAdminUser || resourceOps.value.Create === true);

const listing = useMarketplaceListing<DataProduct>({
  searchIndex: 'dataProduct',
  filterKeys: DATAPRODUCT_DEFAULT_QUICK_FILTERS,
  filterConfigs: DATAPRODUCT_FILTERS,
  mapHits: mapProductHits,
});

const products = listing.items;
const loading = listing.loading;
const errorMessage = listing.errorMessage;
const total = listing.total;

function mapProductHits(hits: SearchHit[]): DataProduct[] {
  return hits.flatMap((hit) => {
    if (!hit.id && !hit.name) {
      return [];
    }
    return [{
      id: hit.id ?? hit.fullyQualifiedName ?? hit.name,
      name: hit.name,
      displayName: hit.displayName,
      description: hit.description,
      fullyQualifiedName: hit.fullyQualifiedName || hit.name,
      owners: hit.owners ?? [],
      experts: hit.experts ?? [],
      tags: hit.tags ?? [],
      domains: hit.domains ?? [],
    }];
  });
}

const columns = computed<EntityListColumn[]>(() => [
  { title: t('crud.name'), dataIndex: 'name', key: 'name' },
  { title: t('crud.owners'), key: 'owners' },
  { title: t('crud.glossaryTerms'), key: 'glossaryTerms' },
  { title: t('governance.dataProducts.domains'), key: 'domains' },
  { title: t('crud.tags'), key: 'tags' },
  { title: t('label.expert-plural'), key: 'experts' },
]);

const rowSelection = computed(() => ({
  selectedRowKeys: selectedKeys.value,
  onChange: (keys: unknown) => {
    selectedKeys.value = (keys as string[]).filter((key) => typeof key === 'string');
  },
}));

function clearSelection(): void {
  selectedKeys.value = [];
}

async function checkPermission(): Promise<void> {
  try {
    resourceOps.value = await permissionStore.getResourcePermission('dataProduct');
  } catch {
    resourceOps.value = {};
  }
}

const personaView = usePersonaViewMode('dataProducts');
const selectedView = ref<PageViewMode | null>(null);
const view = computed<PageViewMode>(() => selectedView.value ?? personaView.value);
const viewOptions = [
  { value: 'table', label: () => h(TableOutlined) },
  { value: 'card', label: () => h(AppstoreOutlined) },
];
const cardItems = computed<EntityCardItem[]>(() =>
  products.value.map((product) => ({
    id: product.id,
    title: entityLabel(product),
    description: product.description,
    meta: joinRefNames(product.domains) || undefined,
    testId: product.id,
  })),
);

function handleViewChange(next: PageViewMode): void {
  selectedView.value = next;
  clearSelection();
}

function onCreated(): void {
  void listing.load();
}

function openProduct(record: DataProduct): void {
  const fqn = record.fullyQualifiedName || record.name || record.id;
  if (!fqn) {
    return;
  }
  void router.push({ name: 'governance-data-product', params: { fqn } });
}

async function onDelete(record: DataProduct): Promise<void> {
  const confirmed = await confirmDelete({
    title: t('crud.deleteTitle'),
    content: t('crud.deleteConfirm', { name: record.displayName || record.name }),
    okText: t('crud.delete'),
    cancelText: t('crud.cancel'),
  });
  if (!confirmed) {
    return;
  }
  try {
    await deleteDataProduct(record.id, { hardDelete: true, recursive: true });
    message.success(t('crud.deletedName', { name: record.displayName || record.name }));
    await listing.load();
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('crud.deleteFailed'));
  }
}

async function onBulkDelete(): Promise<void> {
  const ids = [...selectedKeys.value];
  if (ids.length === 0 || bulkDeleting.value) {
    return;
  }
  const confirmed = await confirmDelete({
    title: t('governance.dataProducts.bulkDeleteTitle'),
    content: t('governance.dataProducts.bulkDeleteConfirm', { count: ids.length }),
    okText: t('crud.delete'),
    cancelText: t('crud.cancel'),
  });
  if (!confirmed) {
    return;
  }
  bulkDeleting.value = true;
  try {
    const results = await Promise.allSettled(
      ids.map((id) => deleteDataProduct(id, { hardDelete: true, recursive: true })),
    );
    const failedNames = results.flatMap((result, index) => {
      if (result.status === 'fulfilled') {
        return [];
      }
      const product = products.value.find((item) => item.id === ids[index]);
      return [product ? product.displayName || product.name : ids[index] ?? ''];
    });
    if (failedNames.length === 0) {
      message.success(t('governance.dataProducts.bulkDeleted', { count: ids.length }));
      clearSelection();
    } else {
      message.error(t('governance.dataProducts.bulkDeleteFailed', { names: failedNames.join(', ') }));
    }
    await listing.load();
    if (failedNames.length > 0) {
      const remaining = new Set(products.value.map((product) => product.id));
      selectedKeys.value = selectedKeys.value.filter((id) => remaining.has(id));
    }
  } finally {
    bulkDeleting.value = false;
  }
}

void checkPermission();
</script>

<template>
  <div
    v-if="selectedKeys.length > 0"
    data-testid="data-products-bulk-bar"
    class="data-products-bulk-bar"
  >
    <Typography.Text strong>
      {{ t('governance.dataProducts.selectedCount', { count: selectedKeys.length }) }}
    </Typography.Text>
    <Button data-testid="data-products-clear-selection" type="link" @click="clearSelection">
      {{ t('crud.clear') }}
    </Button>
    <span class="data-products-bulk-bar__spacer" />
    <Button
      danger
      data-testid="data-products-bulk-delete"
      :loading="bulkDeleting"
      @click="onBulkDelete"
    >
      {{ t('crud.delete') }}
    </Button>
  </div>
  <EntityListShell
    :title="t('governance.dataProducts.title')"
    :lead="t('governance.dataProducts.lead')"
    :loading="loading"
    :error="errorMessage"
    :columns="columns"
    :data-source="products"
    table-test-id="data-products-table"
    show-row-actions
    show-edit-action
    show-search
    :search-value="listing.searchInput.value"
    :search-placeholder="t('governance.dataProducts.searchPlaceholder')"
    :row-selection="rowSelection"
    :total="total"
    numeric-paging
    :current-page="listing.currentPage.value"
    :page-size="listing.pageSize"
    @update:search-value="listing.onSearchInput"
    @search="listing.onSearchEnter"
    @refresh="listing.load"
    @page-change="listing.handlePageChange"
    @view="(record) => openProduct(record as DataProduct)"
    @edit="(record) => openProduct(record as DataProduct)"
    @delete="(record) => onDelete(record as DataProduct)"
  >
    <template #actions>
      <Segmented
        :value="view"
        :options="viewOptions"
        data-testid="data-products-view-toggle"
        @update:value="handleViewChange($event as PageViewMode)"
      />
      <Button v-if="canCreate" type="primary" data-testid="create-data-product" @click="createOpen = true">
        {{ t('governance.dataProducts.create') }}
      </Button>
    </template>
    <template #filters>
      <MarketplaceListingQuickFilters
        :configs="DATAPRODUCT_FILTERS"
        :model-value="listing.filters.value"
        :aggregations="listing.aggregations.value"
        search-index="dataProduct"
        :default-query-filter="listing.defaultQueryFilter"
        @change="listing.handleFilterChange"
        @clear-all="listing.handleClearAll"
      />
    </template>
    <template v-if="view === 'card'" #content>
      <EntityCardGrid
        :items="cardItems"
        show-delete
        test-id="data-products-cards"
        @open="(id) => openProduct(products.find((product) => product.id === id) as DataProduct)"
        @delete="(id) => onDelete(products.find((product) => product.id === id) as DataProduct)"
      />
    </template>
    <template #empty>
      <NoSearchResultsPlaceholder
        v-if="listing.isSearchOrFilterActive.value"
        :title="t('label.no-matching-results')"
        :description="t('message.check-spelling-or-try-different-term')"
        test-id="entity-list-empty"
        :actions="[{ key: 'clear-filters', label: t('label.clear-entity', { entity: t('label.all') }), color: 'primary', testId: 'listing-empty-clear', onPress: listing.handleClearAll }]"
      />
      <NoDataPlaceholder
        v-else
        :title="t('label.no-data-products-yet')"
        :description="t('label.no-data-products-yet-description')"
        test-id="entity-list-empty"
        :actions="canCreate ? [{ key: 'add-data-product', label: t('label.add-entity', { entity: t('label.data-product') }), color: 'primary', icon: PlusOutlined, testId: 'listing-empty-create', onPress: () => { createOpen = true; } }] : undefined"
      />
    </template>
    <template #bodyCell="{ column, record }">
      <template v-if="column.key === 'name'">
        <a
          href="#"
          :data-testid="`data-product-row-${(record as DataProduct).id}`"
          @click.prevent="openProduct(record as DataProduct)"
        >
          {{ entityLabel(record as DataProduct) }}
        </a>
      </template>
      <template v-else-if="column.key === 'owners'">
        {{ joinRefNames((record as DataProduct).owners) || '—' }}
      </template>
      <template v-else-if="column.key === 'glossaryTerms'">
        {{ ((record as DataProduct).tags ?? []).filter((tag) => tag.source === 'Glossary').map((tag) => tag.name || tag.tagFQN).join(', ') || '—' }}
      </template>
      <template v-else-if="column.key === 'domains'">
        {{ joinRefNames((record as DataProduct).domains) || '—' }}
      </template>
      <template v-else-if="column.key === 'tags'">
        {{ ((record as DataProduct).tags ?? []).filter((tag) => tag.source !== 'Glossary').map((tag) => tag.name || tag.tagFQN).join(', ') || '—' }}
      </template>
      <template v-else-if="column.key === 'experts'">
        {{ joinRefNames((record as DataProduct).experts) || '—' }}
      </template>
    </template>
  </EntityListShell>
  <DataProductCreateDrawer v-model:open="createOpen" @created="onCreated" />
</template>

<style scoped>
.data-products-bulk-bar {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 12px;
  margin-bottom: 12px;
  background: var(--sm-color-primary-bg);
  border-radius: 8px;
}

.data-products-bulk-bar__spacer {
  flex: 1;
}
</style>
