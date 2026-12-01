<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
import { computed, h, ref } from 'vue';
import { useI18n } from 'vue-i18n';
import { useRouter } from 'vue-router';
import { Button, Segmented, Typography, message } from 'ant-design-vue';
import { AppstoreOutlined, ApartmentOutlined, PlusOutlined, TableOutlined } from '@ant-design/icons-vue';
import { deleteDomain } from '@/api/domains';
import NoDataPlaceholder from '@/components/shared/NoDataPlaceholder.vue';
import NoSearchResultsPlaceholder from '@/components/shared/NoSearchResultsPlaceholder.vue';
import { usePersonaViewMode } from '@/composables/usePersonaViewMode';
import EntityCardGrid, { type EntityCardItem } from '@/features/crud/EntityCardGrid.vue';
import { confirmDelete } from '@/features/crud/confirmDelete';
import EntityListShell from '@/features/crud/EntityListShell.vue';
import { entityLabel } from '@/features/crud/paging';
import type { EntityListColumn } from '@/features/crud/types';
import DomainCreateDrawer from '@/features/marketplace/DomainCreateDrawer.vue';
import MarketplaceListingQuickFilters from '@/features/marketplace/MarketplaceListingQuickFilters.vue';
import { useMarketplaceListing } from '@/features/marketplace/useMarketplaceListing';
import {
  DOMAIN_DEFAULT_QUICK_FILTERS,
  DOMAIN_FILTERS,
  domainRootBaseFilter,
} from '@/catalog/marketplaceListingFilters';
import { usePermissionStore } from '@/stores/permissions';
import type { SearchHit } from '@/types/api';
import type { Domain } from '@/types/governance';
import type { PageViewMode } from '@/types/persona';
import DomainTreeView from './DomainTreeView.vue';

const { t } = useI18n();
const router = useRouter();
const permissionStore = usePermissionStore();
const createOpen = ref(false);
const selectedKeys = ref<string[]>([]);
const bulkDeleting = ref(false);
const treeRefreshToken = ref(0);
const resourceOps = ref<Record<string, boolean>>({});
const canCreate = computed(() => permissionStore.isAdminUser || resourceOps.value.Create === true);

const listing = useMarketplaceListing<Domain>({
  searchIndex: 'domain',
  filterKeys: DOMAIN_DEFAULT_QUICK_FILTERS,
  filterConfigs: DOMAIN_FILTERS,
  baseFilter: JSON.stringify(domainRootBaseFilter()),
  mapHits: mapDomainHits,
});

const domains = listing.items;
const loading = listing.loading;
const errorMessage = listing.errorMessage;
const total = listing.total;

function mapDomainHits(hits: SearchHit[]): Domain[] {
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
      domainType: hit.domainType || 'Source-aligned',
      parent: hit.parent,
      owners: hit.owners ?? [],
      experts: hit.experts ?? [],
      tags: hit.tags ?? [],
      childrenCount: hit.childrenCount,
    }];
  });
}

const columns = computed<EntityListColumn[]>(() => [
  { title: t('crud.name'), dataIndex: 'name', key: 'name' },
  { title: t('crud.owners'), key: 'owners' },
  { title: t('crud.glossaryTerms'), key: 'glossaryTerms' },
  { title: t('governance.domains.type'), dataIndex: 'domainType', key: 'domainType', width: 180 },
  { title: t('crud.tags'), key: 'tags' },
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
    resourceOps.value = await permissionStore.getResourcePermission('domain');
  } catch {
    resourceOps.value = {};
  }
}

const personaView = usePersonaViewMode('domains');
const selectedView = ref<PageViewMode | null>(null);
const view = computed<PageViewMode>(() => selectedView.value ?? personaView.value);
const viewOptions = [
  { value: 'table', label: () => h(TableOutlined) },
  { value: 'card', label: () => h(AppstoreOutlined) },
  { value: 'tree', label: () => h(ApartmentOutlined) },
];
const cardItems = computed<EntityCardItem[]>(() =>
  domains.value.map((domain) => ({
    id: domain.id,
    title: entityLabel(domain),
    description: domain.description,
    meta: domain.domainType,
    testId: domain.id,
  })),
);

function handleViewChange(next: PageViewMode): void {
  selectedView.value = next;
  clearSelection();
}

function onCreated(): void {
  treeRefreshToken.value += 1;
  void listing.load();
}

function openDomain(record: Domain): void {
  if (!record.fullyQualifiedName) {
    return;
  }
  void router.push({ name: 'governance-domain', params: { fqn: record.fullyQualifiedName } });
}

async function onDelete(record: Domain): Promise<void> {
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
    await deleteDomain(record.id, { hardDelete: true, recursive: true });
    message.success(t('crud.deletedName', { name: record.displayName || record.name }));
    treeRefreshToken.value += 1;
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
    title: t('governance.domains.bulkDeleteTitle'),
    content: t('governance.domains.bulkDeleteConfirm', { count: ids.length }),
    okText: t('crud.delete'),
    cancelText: t('crud.cancel'),
  });
  if (!confirmed) {
    return;
  }
  bulkDeleting.value = true;
  try {
    const results = await Promise.allSettled(
      ids.map((id) => deleteDomain(id, { hardDelete: true, recursive: true })),
    );
    const failedNames = results.flatMap((result, index) => {
      if (result.status === 'fulfilled') {
        return [];
      }
      const domain = domains.value.find((item) => item.id === ids[index]);
      return [domain ? domain.displayName || domain.name : ids[index] ?? ''];
    });
    if (failedNames.length === 0) {
      message.success(t('governance.domains.bulkDeleted', { count: ids.length }));
      clearSelection();
      treeRefreshToken.value += 1;
    } else {
      message.error(t('governance.domains.bulkDeleteFailed', { names: failedNames.join(', ') }));
    }
    await listing.load();
    if (failedNames.length > 0) {
      const remaining = new Set(domains.value.map((domain) => domain.id));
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
    data-testid="domains-bulk-bar"
    class="domains-bulk-bar"
  >
    <Typography.Text strong>
      {{ t('governance.domains.selectedCount', { count: selectedKeys.length }) }}
    </Typography.Text>
    <Button data-testid="domains-clear-selection" type="link" @click="clearSelection">
      {{ t('crud.clear') }}
    </Button>
    <span class="domains-bulk-bar__spacer" />
    <Button
      danger
      data-testid="domains-bulk-delete"
      :loading="bulkDeleting"
      @click="onBulkDelete"
    >
      {{ t('crud.delete') }}
    </Button>
  </div>
  <EntityListShell
    :title="t('governance.domains.title')"
    :lead="t('governance.domains.lead')"
    :loading="loading"
    :error="errorMessage"
    :columns="columns"
    :data-source="domains"
    table-test-id="domains-table"
    show-row-actions
    show-edit-action
    show-search
    :search-value="listing.searchInput.value"
    :search-placeholder="t('governance.domains.searchPlaceholder')"
    :row-selection="rowSelection"
    :total="total"
    numeric-paging
    :current-page="listing.currentPage.value"
    :page-size="listing.pageSize"
    :show-content-when-empty="view === 'tree'"
    @update:search-value="listing.onSearchInput"
    @search="listing.onSearchEnter"
    @refresh="listing.load"
    @page-change="listing.handlePageChange"
    @view="(record) => openDomain(record as Domain)"
    @edit="(record) => openDomain(record as Domain)"
    @delete="(record) => onDelete(record as Domain)"
  >
    <template #actions>
      <Segmented
        :value="view"
        :options="viewOptions"
        data-testid="domains-view-toggle"
        @update:value="handleViewChange($event as PageViewMode)"
      />
      <Button v-if="canCreate" type="primary" data-testid="create-domain" @click="createOpen = true">
        {{ t('governance.domains.create') }}
      </Button>
    </template>
    <template #filters>
      <MarketplaceListingQuickFilters
        :configs="DOMAIN_FILTERS"
        :model-value="listing.filters.value"
        :aggregations="listing.aggregations.value"
        search-index="domain"
        :default-query-filter="listing.defaultQueryFilter"
        @change="listing.handleFilterChange"
        @clear-all="listing.handleClearAll"
      />
    </template>
    <template v-if="view === 'card'" #content>
      <EntityCardGrid
        :items="cardItems"
        show-delete
        test-id="domains-cards"
        @open="(id) => openDomain(domains.find((domain) => domain.id === id) as Domain)"
        @delete="(id) => onDelete(domains.find((domain) => domain.id === id) as Domain)"
      />
    </template>
    <template v-if="view === 'tree'" #content>
      <DomainTreeView
        :search-query="listing.appliedSearch.value"
        :filters="listing.filters.value"
        :refresh-token="treeRefreshToken"
        :can-create="canCreate"
        @open="(domain) => openDomain(domain)"
        @clear-search="listing.handleClearAll"
        @add="createOpen = true"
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
        :title="t('label.no-domains-yet')"
        :description="t('label.no-domains-yet-description')"
        test-id="entity-list-empty"
        :actions="canCreate ? [{ key: 'add-domain', label: t('label.add-entity', { entity: t('label.domain') }), color: 'primary', icon: PlusOutlined, testId: 'listing-empty-create', onPress: () => { createOpen = true; } }] : undefined"
      />
    </template>
    <template #bodyCell="{ column, record }">
      <template v-if="column.key === 'name'">
        <a
          href="#"
          :data-testid="`domain-row-${(record as Domain).id}`"
          @click.prevent="openDomain(record as Domain)"
        >
          {{ entityLabel(record as Domain) }}
        </a>
      </template>
      <template v-else-if="column.key === 'owners'">
        {{ ((record as Domain).owners ?? []).map((o) => o.displayName || o.name).join(', ') || '—' }}
      </template>
      <template v-else-if="column.key === 'glossaryTerms'">
        {{ ((record as Domain).tags ?? []).filter((tag) => tag.source === 'Glossary').map((tag) => tag.name || tag.tagFQN).join(', ') || '—' }}
      </template>
      <template v-else-if="column.key === 'tags'">
        {{ ((record as Domain).tags ?? []).filter((tag) => tag.source !== 'Glossary').map((tag) => tag.name || tag.tagFQN).join(', ') || '—' }}
      </template>
    </template>
  </EntityListShell>
  <DomainCreateDrawer v-model:open="createOpen" @created="onCreated" />
</template>

<style scoped>
.domains-bulk-bar {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 12px;
  margin-bottom: 12px;
  background: var(--sm-color-primary-bg);
  border-radius: 8px;
}

.domains-bulk-bar__spacer {
  flex: 1;
}
</style>
