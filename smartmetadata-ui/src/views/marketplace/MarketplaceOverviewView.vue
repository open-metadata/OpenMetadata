<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue';
import { useI18n } from 'vue-i18n';
import { useRouter } from 'vue-router';
import { Alert, Button, Card, Input, List, Space, Switch, Typography, message } from 'ant-design-vue';
import PageHeader from '@/components/shared/PageHeader.vue';
import MarketplaceDataProductsWidget from '@/components/widgets/MarketplaceDataProductsWidget.vue';
import MarketplaceDomainsWidget from '@/components/widgets/MarketplaceDomainsWidget.vue';
import { permissionFlags } from '@/api/permissions';
import { usePermissionStore } from '@/stores/permissions';
import { listAnnouncements, parseAnnouncementEntityLink } from '@/api/announcements';
import { getDataProductByName } from '@/api/dataProducts';
import { getDomainByName } from '@/api/domains';
import { getNLPEnabledStatus, nlqSearch, searchAssets } from '@/api/search';
import type { SearchHit } from '@/types/api';
import type { Announcement } from '@/types/collaboration';
import DataProductCreateDrawer from '@/features/marketplace/DataProductCreateDrawer.vue';
import DomainCreateDrawer from '@/features/marketplace/DomainCreateDrawer.vue';
import { useAuthStore } from '@/stores/auth';
import { usePersonaStore } from '@/stores/persona';
import { getPersonaPage } from '@/views/admin/personaPage';
import {
  DEFAULT_MARKETPLACE_WIDGET_ENTRIES,
  resolveMarketplaceWidgetEntries,
  type MarketplaceWidgetEntry,
} from './marketplaceLayout';

const { t } = useI18n();
const router = useRouter();
const authStore = useAuthStore();
const personaStore = usePersonaStore();

/**
 * B3-6 / ruling c*: the widget column. The persona document is the
 * store's (loaded on mount below, refreshed by the persona switcher),
 * so the column reacts to persona switches without a watcher here.
 * No selected persona, no document, or a document without a
 * DataMarketplace page all resolve to the default entries inside the
 * helper; a layout fetch failure leaves the store document null,
 * which is the same default. Entries render one widget each, in
 * order, with no dedup — a repeated kind renders twice, as
 * officially. A non-empty object layout throws from the resolver
 * (C-4 §4.4 D4) instead of silently defaulting; the column then
 * renders the explicit error state and no widgets.
 */
const widgetColumn = computed<{ entries: MarketplaceWidgetEntry[]; error: boolean }>(() => {
  try {
    return {
      entries: personaStore.selectedPersona
        ? resolveMarketplaceWidgetEntries(
            getPersonaPage(personaStore.document, 'DataMarketplace'),
          )
        : [...DEFAULT_MARKETPLACE_WIDGET_ENTRIES],
      error: false,
    };
  } catch {
    return { entries: [], error: true };
  }
});

/**
 * Official page shape (pages/DataMarketplacePage + DataMarketplaceClassBase):
 * a greeting + search hero, an announcements widget, then the widget
 * column — data products first, domains second by default. The official
 * widgets search the search index (dataProduct / domain, updatedAt desc,
 * 3 cards). B3-6 reader: when a persona is selected, the column follows
 * that persona's DataMarketplace page layout (overview-tab layout first,
 * then page layout, else the default entries); unknown layout entries
 * are skipped, repeated kinds render per entry, and the column is
 * full-width with content-driven height (ruling c*). The hero and
 * announcements stay fixed above the column — official renders them
 * outside the layout too.
 */
const permissionStore = usePermissionStore();

/**
 * D-2 batch 5b: the two marketplace widgets own their lists now, so the
 * view keeps only the Create gates (resource-level Create, OR the P1
 * admin line; fail-closed on a fetch failure) and the widget refresh
 * handles. The widgets fetch on mount and expose `refresh()`; the
 * registry is keyed by layout entry because a repeated kind renders
 * twice and every instance must re-fetch after a create.
 */
const canCreateDataProduct = ref(false);
const canCreateDomain = ref(false);
type MarketplaceWidgetHandle = { refresh: () => Promise<void> };
const widgetHandles = new Map<string, MarketplaceWidgetHandle>();
function setWidgetHandle(kind: string, index: number, el: unknown): void {
  const key = `${kind}:${index}`;
  if (el && typeof el === 'object' && 'refresh' in el && typeof (el as MarketplaceWidgetHandle).refresh === 'function') {
    widgetHandles.set(key, el as MarketplaceWidgetHandle);
  } else {
    widgetHandles.delete(key);
  }
}
async function refreshWidgets(kind: 'data-products' | 'domains'): Promise<void> {
  await Promise.all(
    [...widgetHandles.entries()]
      .filter(([key]) => key.startsWith(`${kind}:`))
      .map(([, handle]) => handle.refresh()),
  );
}
void (async () => {
  try {
    const [dp, domain] = await Promise.all([
      permissionStore.getResourcePermission('dataProduct'),
      permissionStore.getResourcePermission('domain'),
    ]);
    canCreateDataProduct.value = permissionStore.isAdminUser || permissionFlags(dp).canCreate;
    canCreateDomain.value = permissionStore.isAdminUser || permissionFlags(domain).canCreate;
  } catch {
    canCreateDataProduct.value = false;
    canCreateDomain.value = false;
  }
})();

const loading = ref(false);
const errorMessage = ref('');
const searchText = ref('');
const searching = ref(false);
const searchProductResults = ref<SearchHit[]>([]);
const searchDomainResults = ref<SearchHit[]>([]);
const hasSearchResults = computed(
  () => searchProductResults.value.length > 0 || searchDomainResults.value.length > 0,
);
// NLQ is offered only when the server reports it enabled (official
// MarketplaceSearchBar isNLPEnabled gate); the switch itself is the
// isNLPActive gate, and NLQ fires on Enter, never on debounced typing.
const nlqEnabled = ref(false);
const nlqActive = ref(false);
const announcements = ref<Announcement[]>([]);
const showDataProductDrawer = ref(false);
const showDomainDrawer = ref(false);

const greeting = computed(() => {
  const name = authStore.displayName;
  return name ? t('marketplace.greeting', { name }) : '';
});

async function loadWidgets(): Promise<void> {
  loading.value = true;
  errorMessage.value = '';
  try {
    const announcementPage = await listAnnouncements({ active: true, limit: 50 });
    // Official announcements widget keeps only domain / data-product items.
    announcements.value = announcementPage.data.filter((item) =>
      (item.entityLink ?? '').includes('::domain::') || (item.entityLink ?? '').includes('::dataProduct::'),
    );
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : t('crud.loadFailed');
  } finally {
    loading.value = false;
  }
}

let searchTimer: ReturnType<typeof setTimeout> | undefined;
function scheduleSearch(): void {
  // NLQ fires on Enter only, matching the official search bar; keyword
  // search keeps the 400ms debounce.
  if (nlqActive.value) {
    return;
  }
  if (searchTimer) {
    clearTimeout(searchTimer);
  }
  searchTimer = setTimeout(() => {
    void runSearch();
  }, 400);
}


const RECENT_SEARCHES_KEY = 'recent-marketplace-searches';
const recentSearches = ref<string[]>([]);

function loadRecentSearches(): void {
  try {
    const raw = window.localStorage.getItem(RECENT_SEARCHES_KEY);
    const parsed = raw ? JSON.parse(raw) as unknown : [];
    recentSearches.value = Array.isArray(parsed)
      ? parsed.filter((item): item is string => typeof item === 'string' && item.trim().length > 0).slice(0, 5)
      : [];
  } catch {
    recentSearches.value = [];
  }
}

function rememberSearch(query: string): void {
  const next = [query, ...recentSearches.value.filter((item) => item !== query)].slice(0, 5);
  recentSearches.value = next;
  try {
    window.localStorage.setItem(RECENT_SEARCHES_KEY, JSON.stringify(next));
  } catch {
    /* ignore quota / private mode */
  }
}

function applyRecentSearch(query: string): void {
  searchText.value = query;
  void runSearch();
}

async function runSearch(): Promise<void> {
  const query = searchText.value.trim();
  if (!query) {
    searchProductResults.value = [];
    searchDomainResults.value = [];
    return;
  }
  rememberSearch(query);
  searching.value = true;
  try {
    if (nlqActive.value) {
      const [productPage, domainPage] = await Promise.all([
        nlqSearch(query, 0, 10, { index: 'dataProduct' }),
        nlqSearch(query, 0, 10, { index: 'domain' }),
      ]);
      searchProductResults.value = productPage.hits;
      searchDomainResults.value = domainPage.hits;
    } else {
      const [productPage, domainPage] = await Promise.all([
        searchAssets(query, 0, 10, { index: 'dataProduct' }),
        searchAssets(query, 0, 10, { index: 'domain' }),
      ]);
      searchProductResults.value = productPage.hits;
      searchDomainResults.value = domainPage.hits;
    }
  } catch {
    searchProductResults.value = [];
    searchDomainResults.value = [];
  } finally {
    searching.value = false;
  }
}

function onNlqToggle(): void {
  if (searchText.value.trim()) {
    void runSearch();
  }
}

/**
 * Official announcements widget click: parse the entityLink and navigate
 * to the entity. Official lands on the entity's activity-feed tab, but
 * this console's detail pages have no feed tab, so the landing is the
 * detail page itself; the fqn→id step is what the widget previously
 * lacked, resolved here via the /name endpoints.
 */
async function openAnnouncement(item: Announcement): Promise<void> {
  const target = parseAnnouncementEntityLink(item.entityLink);
  if (!target) {
    return;
  }
  try {
    if (target.entityType === 'domain') {
      const domain = await getDomainByName(target.fullyQualifiedName);
      if (domain.fullyQualifiedName) {
        await router.push({ name: 'governance-domain', params: { fqn: domain.fullyQualifiedName } });
      }
    } else {
      const product = await getDataProductByName(target.fullyQualifiedName);
      if (product.id) {
        await router.push({ name: 'governance-data-product', params: { fqn: product.fullyQualifiedName || product.name || product.id } });
      }
    }
  } catch {
    message.error(t('marketplace.openFailed'));
  }
}

function openHit(hit: SearchHit): void {
  if (!hit.id) {
    return;
  }
  if (hit.entityType === 'domain') {
    void router.push({ name: 'governance-domain', params: { fqn: hit.fullyQualifiedName } });
  } else {
    void router.push({ name: 'governance-data-product', params: { fqn: hit.fullyQualifiedName || hit.name || hit.id } });
  }
}

function hitLabel(hit: SearchHit): string {
  return hit.displayName || hit.name;
}

function onDataProductCreated(): void {
  void refreshWidgets('data-products');
}

function onDomainCreated(): void {
  void refreshWidgets('domains');
}

onMounted(() => {
  loadRecentSearches();
  void loadWidgets();
  // The persona document drives widgetColumn above; loading it here (and
  // skipping when the switcher already loaded it) is what makes a
  // stored or default persona's layout apply on first render.
  void personaStore.ensureLoaded().then(() => {
    if (!personaStore.documentLoaded && !personaStore.documentLoading) {
      void personaStore.loadDocument();
    }
  });
  void getNLPEnabledStatus()
    .then((enabled) => {
      nlqEnabled.value = enabled;
    })
    .catch(() => {
      nlqEnabled.value = false;
    });
});

onUnmounted(() => {
  if (searchTimer) {
    clearTimeout(searchTimer);
  }
});
</script>

<template>
  <div data-testid="marketplace-overview" data-tour-step="data-marketplace" data-tour-page>
    <PageHeader :header="t('marketplace.title')" :sub-header="t('marketplace.lead')" />
    <Typography.Text v-if="errorMessage" type="danger" data-testid="marketplace-error">
      {{ errorMessage }}
    </Typography.Text>
    <Card style="margin-bottom: 16px" data-testid="marketplace-hero">
      <Typography.Paragraph v-if="greeting" type="secondary" data-testid="marketplace-greeting" style="margin: 0">
        {{ greeting }}
      </Typography.Paragraph>
      <Typography.Paragraph type="secondary" style="margin: 8px 0 16px">
        {{ t('marketplace.subtitle') }}
      </Typography.Paragraph>
      <Input.Search
        v-model:value="searchText"
        data-testid="marketplace-search"
        :placeholder="t('marketplace.searchPlaceholder')"
        :loading="searching"
        @input="scheduleSearch"
        @search="runSearch"
      />
      <Space v-if="nlqEnabled" style="margin-top: 8px">
        <Switch v-model:checked="nlqActive" data-testid="marketplace-nlq-toggle" @change="onNlqToggle" />
        <Typography.Text type="secondary">{{ t('marketplace.nlq') }}</Typography.Text>
      </Space>
      <div v-if="!hasSearchResults && recentSearches.length > 0" data-testid="marketplace-recent-searches" style="margin-top: 8px">
        <Typography.Text type="secondary">{{ t('marketplace.recentSearches') }}</Typography.Text>
        <Button
          v-for="item in recentSearches"
          :key="item"
          type="link"
          :data-testid="`marketplace-recent-search-${item}`"
          @click="applyRecentSearch(item)"
        >
          {{ item }}
        </Button>
      </div>
      <div
        v-if="hasSearchResults"
        data-testid="marketplace-search-results"
        style="margin-top: 12px"
      >
        <div v-if="searchProductResults.length > 0" data-testid="marketplace-search-data-products">
          <Typography.Text strong>{{ t('marketplace.dataProducts') }}</Typography.Text>
          <List :data-source="searchProductResults">
            <template #renderItem="{ item }">
              <List.Item>
                <Button type="link" @click="openHit(item as SearchHit)">
                  {{ hitLabel(item as SearchHit) }}
                </Button>
              </List.Item>
            </template>
          </List>
        </div>
        <div v-if="searchDomainResults.length > 0" data-testid="marketplace-search-domains">
          <Typography.Text strong>{{ t('marketplace.domains') }}</Typography.Text>
          <List :data-source="searchDomainResults">
            <template #renderItem="{ item }">
              <List.Item>
                <Button type="link" @click="openHit(item as SearchHit)">
                  {{ hitLabel(item as SearchHit) }}
                </Button>
              </List.Item>
            </template>
          </List>
        </div>
      </div>
    </Card>
    <Card
      v-if="announcements.length > 0"
      :title="t('marketplace.announcements')"
      :loading="loading"
      style="margin-bottom: 16px"
      data-testid="marketplace-announcements"
    >
      <List :data-source="announcements">
        <template #renderItem="{ item }">
          <List.Item
            data-testid="marketplace-announcement-item"
            style="cursor: pointer"
            @click="openAnnouncement(item as Announcement)"
          >
            <List.Item.Meta
              :title="(item as Announcement).displayName || (item as Announcement).name"
              :description="(item as Announcement).description"
            />
          </List.Item>
        </template>
      </List>
    </Card>
    <Alert
      v-if="widgetColumn.error"
      type="error"
      show-icon
      :message="t('shared.loadFailed')"
      data-testid="marketplace-layout-error"
    />
    <div v-else class="marketplace-widget-column">
      <div v-for="(entry, index) in widgetColumn.entries" :key="`${entry.layoutKey}:${index}`">
        <MarketplaceDataProductsWidget
          v-if="entry.key === 'data-products'"
          :ref="(el) => setWidgetHandle('data-products', index, el)"
          :can-create="canCreateDataProduct"
          @add="showDataProductDrawer = true"
          @view-all="router.push({ name: 'governance-data-products' })"
          @open="openHit"
        />
        <MarketplaceDomainsWidget
          v-else
          :ref="(el) => setWidgetHandle('domains', index, el)"
          :can-create="canCreateDomain"
          @add="showDomainDrawer = true"
          @view-all="router.push({ name: 'governance-domains' })"
          @open="openHit"
        />
      </div>
    </div>
    <DataProductCreateDrawer
      v-model:open="showDataProductDrawer"
      @created="onDataProductCreated"
    />
    <DomainCreateDrawer
      v-model:open="showDomainDrawer"
      @created="onDomainCreated"
    />
  </div>
</template>

<style scoped>
/* Ruling c*: the widget column is a full-width vertical stack, one
   widget per layout entry, each sized by its content. */
.marketplace-widget-column {
  display: flex;
  flex-direction: column;
  gap: 16px;
}
</style>
