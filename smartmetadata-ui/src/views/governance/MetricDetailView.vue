<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue';
import { useI18n } from 'vue-i18n';
import { useRouter } from 'vue-router';
import { useOfficialMetricTab } from '@/composables/useOfficialMetricTab';
import { Button, Descriptions, Empty, Skeleton, message } from 'ant-design-vue';
import { fetchAssetDetail } from '@/api/entities';
import { deleteMetricAsync, fetchMetricLinkedAssetIds, patchMetric } from '@/api/metrics';
import { getMetricAssetSelectionQueryFilter } from '@/catalog/metricAssets';
import { openSearchHit } from '@/catalog/entityRoutes';
import {
  certificationPatch,
  descriptionPatch,
  domainsPatch,
  extensionPatch,
  ownersPatch,
  tagsPatch,
  type TagLabelInput,
} from '@/governance/assetPatch';
import { loadGovernanceCatalog, type GovernanceCatalog } from '@/governance/catalogOptions';
import { getDerivedPermissionFlags } from '@/api/permissions';
import type { JsonPatchOp } from '@/admin/jsonPatch';
import { setFieldPatch } from '@/admin/jsonPatch';
import EntityDescriptionCell from '@/components/shared/EntityDescriptionCell.vue';
import MetricCreateDrawer from '@/components/governance/MetricCreateDrawer.vue';
import WidgetCertificationCell from '@/components/shared/widgets/WidgetCertificationCell.vue';
import WidgetDomainCell from '@/components/shared/widgets/WidgetDomainCell.vue';
import WidgetKnowledgePagesCell from '@/components/shared/widgets/WidgetKnowledgePagesCell.vue';
import WidgetMetricHierarchyCell from '@/components/shared/widgets/WidgetMetricHierarchyCell.vue';
import WidgetOwnersCell from '@/components/shared/widgets/WidgetOwnersCell.vue';
import WidgetRelatedMetricsCell from '@/components/shared/widgets/WidgetRelatedMetricsCell.vue';
import WidgetTagsCell from '@/components/shared/widgets/WidgetTagsCell.vue';
import WidgetTierCell from '@/components/shared/widgets/WidgetTierCell.vue';
import MetricDefinitionWidget from '@/components/widgets/MetricDefinitionWidget.vue';
import { useMetricCreateDrawer } from '@/features/metrics/useMetricCreateDrawer';
import { usePermissionStore } from '@/stores/permissions';
import { useEntityPermissions } from '@/composables/useEntityPermissions';
import { listEntityActivity } from '@/api/activity';
import { listConversations } from '@/api/conversations';
import { listCustomProperties } from '@/api/customProperties';
import { DetailWidgetKeys } from '@/catalog/detailWidgetDispatch';
import { entityDetailTabDefs } from '@/catalog/entityDetailTabs';
import GenericTab from '@/components/customize/GenericTab.vue';
import LineageCanvas from '@/components/lineage/LineageCanvas.vue';
import { resolveWidgetLayout, isLargeWidget } from '@/composables/customizeWidgetLayout';
import { getCustomPropertiesWidgetSettings } from '@/views/admin/persona/editors/customPropertiesWidgetSettings';
import { findCustomizedTabEntry, getDetailsTabWithNewLabel, useCustomPages } from '@/composables/useCustomPages';
import { isWidgetLayoutTab } from '@/views/admin/persona/editors/customizePageData';
import ActivityFeedTab from '@/features/activity/ActivityFeedTab.vue';
import AssetCustomPropertiesPanel from '@/features/crud/AssetCustomPropertiesPanel.vue';
import EntityDetailShell from '@/features/crud/EntityDetailShell.vue';
import AssetsTabs from '@/features/governance/AssetsTabs.vue';
import AssetSelectionModal from '@/features/governance/AssetSelectionModal.vue';
import ExplorePreview from '@/features/explore/ExplorePreview.vue';
import { confirmDelete } from '@/features/crud/confirmDelete';
import { entityLabel, joinRefNames } from '@/features/crud/paging';
import { toEntityLink } from '@/quality/entityLink';
import type { EntityBreadcrumb, EntityDetailTab } from '@/features/crud/types';
import type { ActivityEvent, Conversation, CustomPropertyDef } from '@/types/collaboration';
import type { AssetDetail, EntityRef, SearchHit } from '@/types/api';

/**
 * Stage 4 metric detail page, following the official MetricDetailsPage
 * shape (FQN lookup, definition fields, version entry) without inventing
 * what the product API does not serve: the page reads the metric entity
 * through the Stage 2 entity detail endpoint (metrics collection,
 * metricExpression/metricType/unitOfMeasurement/granularity fields).
 * The description write goes through PATCH /v1/metrics/{id} (official
 * patchMetric; the server is the pin tree, so the endpoint exists with
 * no backend change). Delete is wired (deleteMetricAsync, recursive
 * async soft delete); single-version detail is a residual, not a
 * button that calls nothing. Official single-version detail is
 * '/metric/:fqn/versions/:version' (EntityRouter ENTITY_VERSION_DETAILS).
 *
 * B-11 tab surface: the five official Metric tabs (METRIC_TABS, from
 * MetricDetailsClassBase.getMetricDetailPageTabsIds) through the
 * EntityDetailShell, with the tab layer (C-4) and widget layer (B-8)
 * following the other governance views. The lineage pane reuses the
 * shared LineageCanvas; the assets pane is the pin MetricAssetsTab
 * (B2-G1: linked ids from getMetricAssets, list via the shared
 * AssetsTabs beside an ExplorePreview); activity and custom
 * properties reuse the shared panels and generic read APIs.
 */
const props = defineProps<{ fqn: string }>();
const { t } = useI18n();
const router = useRouter();
const loading = ref(true);
const errorMessage = ref('');
const metric = ref<AssetDetail | null>(null);
const { activeTab } = useOfficialMetricTab();
const activity = ref<ActivityEvent[]>([]);
const conversations = ref<Conversation[]>([]);
const collaborationError = ref('');
const customProperties = ref<CustomPropertyDef[]>([]);
const customPropsError = ref('');

/**
 * D-4: the composable fetches the metric's permissions by FQN and
 * derives the flags (deleted-gated). A fetch failure is toasted once
 * via the error watcher; the flags stay all-false (fail-closed).
 */
const metricPermissions = useEntityPermissions(
  'metric',
  () => metric.value?.fullyQualifiedName || metric.value?.name || '',
  { deleted: () => metric.value?.deleted === true },
);
const canEditDescription = computed(() => metricPermissions.canEditDescription.value);
const permissionStore = usePermissionStore();
/**
 * D-4 delete gate (pin DataAssetsHeader canDelete; the view has no edit
 * affordance — Metric is read-only here). Delete is the soft-delete
 * action, so it additionally requires !deleted. The P1 admin line ORs
 * in on top.
 */
const canDeleteMetric = computed(
  () =>
    metric.value?.deleted !== true &&
    (permissionStore.isAdminUser || metricPermissions.canDelete.value),
);

/**
 * D-2 batch 5c: the three grid-editable metric widgets. RelatedMetrics
 * edits under the derived canEditAll flag, never on a deleted metric
 * (official RelatedMetrics gate). The hierarchy add-child button reads
 * the raw Create permission with no derivation (A8 §2.3 exception 2)
 * and the P1 admin line on top, never on a deleted metric. The create
 * drawer handle is created once per view and handed to both the cell
 * and the drawer, so the cell's button opens the mounted drawer.
 */
const createDrawer = useMetricCreateDrawer();
const hierarchyRefreshKey = ref(0);
const canEditRelatedMetrics = computed(
  () => metricPermissions.canEditAll.value && metric.value?.deleted !== true,
);
const canAddChildMetric = computed(
  () =>
    (permissionStore.isAdminUser || metricPermissions.permissions.value.Create === true) &&
    metric.value?.deleted !== true,
);

/**
 * Official RelatedMetrics save: patchMetric with a relatedMetrics JSON
 * Patch. Throws on failure so the cell keeps its editor open.
 */
async function onRelatedMetricsChange(refs: EntityRef[]): Promise<void> {
  if (!metric.value?.id) {
    return;
  }
  await patchMetric(
    metric.value.id,
    setFieldPatch('/relatedMetrics', metric.value.relatedMetrics, refs),
  );
  message.success(t('crud.updated'));
  await load();
}

function onAddChildMetric(): void {
  if (metric.value) {
    createDrawer.openDrawer(metric.value.fullyQualifiedName);
  }
}

async function onChildMetricCreated(): Promise<void> {
  hierarchyRefreshKey.value += 1;
  await load();
}
/** Custom-properties read gate: null while the permission fetch is still resolving. */
const customPropsCanView = computed<boolean | null>(() =>
  metricPermissions.isLoading.value ? null : metricPermissions.can('ViewCustomFields'),
);

/**
 * D-2 batch 2 widget-cell gates (P1 dual line): each action gate ORs
 * `isAdminUser` with the derived flag — never only one. The composable
 * exposes only the named flags it owns; the rest go through its generic
 * `can(op)` escape hatch, which applies the same prioritization and
 * deleted gating.
 */
const catalog = ref<GovernanceCatalog>({ owners: [], tags: [], domains: [] });
const canEditTags = computed(() => permissionStore.isAdminUser || metricPermissions.can('EditTags'));
const canEditGlossaryTerms = computed(
  () => permissionStore.isAdminUser || metricPermissions.can('EditGlossaryTerms'),
);
const canEditOwners = computed(() => permissionStore.isAdminUser || metricPermissions.can('EditOwners'));
const canEditDomains = computed(() => permissionStore.isAdminUser || metricPermissions.can('EditDomains'));
const canEditTier = computed(() => permissionStore.isAdminUser || metricPermissions.can('EditTier'));
const canEditCertification = computed(
  () => permissionStore.isAdminUser || metricPermissions.can('EditCertification'),
);
const canEditCustomProperties = computed(
  () => permissionStore.isAdminUser || metricPermissions.can('EditCustomFields'),
);
watch(
  () => metricPermissions.error.value,
  (error) => {
    if (error) {
      message.error(error instanceof Error ? error.message : t('crud.loadFailed'));
    }
  },
);

/**
 * D-3 description-cell save: official patchMetric (PATCH /v1/metrics/{id})
 * with a description JSON Patch. Throws on failure so the cell keeps
 * its editor open.
 */
async function onDescriptionUpdate(description: string): Promise<void> {
  if (!metric.value?.id) {
    return;
  }
  await patchMetric(metric.value.id, descriptionPatch(metric.value.description, description));
  message.success(t('crud.updated'));
  await load();
}

/**
 * D-2 batch 2 widget-cell saves: each is one field's JSON Patch via
 * patchMetric. Each throws on failure so the cell keeps its editor open.
 */
async function onTagsChange(tags: TagLabelInput[]): Promise<void> {
  if (!metric.value?.id) {
    return;
  }
  await patchMetric(metric.value.id, tagsPatch(metric.value.tags, tags));
  message.success(t('crud.updated'));
  await load();
}

/**
 * D-2 batch 5b metric definition: the pin `MetricDefinitionCard` call
 * site derives `canEditAll` WITHOUT the `deleted` flag
 * (`MetricDefinitionCard.tsx:391`); the widget hides the Edit button
 * itself when the metric is deleted. The admin line is the P1 dual
 * line; fail-closed until the permission operations resolve.
 */
const metricDefinitionCanEdit = computed(
  () =>
    permissionStore.isAdminUser ||
    getDerivedPermissionFlags(metricPermissions.permissions.value).canEditAll,
);

/**
 * D-TAB-3 (lineage batch L6): pin EntityLineageTab receives hasEditAccess
 * per entity; the metric page derives it from the same composable as
 * every other gate here (deleted-gated, fail-closed), with the P1 admin
 * line on top.
 */
const lineageHasEditAccess = computed(
  () => permissionStore.isAdminUser || metricPermissions.can('EditLineage'),
);

/**
 * B2-G1: pin MetricAssetsTab (components/Metric/MetricDetails/
 * MetricDetails.tsx:99-104, 259-289) — the linked asset ids come from
 * GET /v1/metrics/{id}/assets, paged at the server cap
 * (useMetricLinkedAssets), and the list itself is the shared
 * AssetsTabs over those ids (MetricPureUtils
 * getMetricAssetsQueryFilter). `null` means "not loaded yet": the tab
 * pill stays hidden until ids are actually known, never masquerading
 * a failed fetch as "no assets" (Tag fetchAssetCount precedent).
 */
const linkedAssetIds = ref<string[] | null>(null);
const linkedAssetsLoading = ref(false);
const linkedAssetsError = ref('');
const previewAsset = ref<SearchHit | undefined>();
const assetModalVisible = ref(false);
const assetsTabRef = ref<{ refreshAssets: () => void } | null>(null);

/** Pin tab count: assetIds.length (MetricUtils.tsx ASSETS label). */
const assetCount = computed<number | undefined>(() => linkedAssetIds.value?.length);

/**
 * Pin MetricDetails assetPermissions (MetricDetails.tsx:259-268):
 * linking and unlinking assets are both EditAll on the metric, so
 * AssetsTabs' Create (add + select) and EditAll (remove) gates
 * collapse onto the same deleted-aware flag. The P1 admin line ORs in
 * on top; the explicit !deleted conjunct is required because the
 * admin line bypasses the composable's deleted gate (same shape as
 * canEditRelatedMetrics above).
 */
const canEditAssets = computed(
  () =>
    metric.value?.deleted !== true &&
    (permissionStore.isAdminUser || metricPermissions.canEditAll.value),
);
const assetPermissions = computed(() => ({
  Create: canEditAssets.value,
  EditAll: canEditAssets.value,
}));

// Pin MetricDetails assetSelectionQueryFilter (MetricDetails.tsx:
// 272-276): already-linked assets and the never-offered entity types
// are excluded from the picker.
const assetModalQueryFilter = computed(() =>
  JSON.stringify(getMetricAssetSelectionQueryFilter(linkedAssetIds.value ?? [])),
);

async function fetchLinkedAssets(): Promise<void> {
  const id = metric.value?.id;
  if (!id) {
    linkedAssetIds.value = [];
    return;
  }
  linkedAssetsLoading.value = true;
  linkedAssetsError.value = '';
  try {
    linkedAssetIds.value = await fetchMetricLinkedAssetIds(id);
  } catch (error) {
    // A failed fetch leaves the previous ids (or null) in place and
    // toasts; the tab shows the error state with a retry instead of
    // claiming the metric has no linked assets.
    linkedAssetsError.value = error instanceof Error ? error.message : t('crud.loadFailed');
    message.error(linkedAssetsError.value);
  } finally {
    linkedAssetsLoading.value = false;
  }
}

function handleAssetClick(hit: SearchHit | undefined): void {
  previewAsset.value = hit;
}

function handleAddAsset(): void {
  assetModalVisible.value = true;
}

/**
 * Pin MetricDetails handleAssetSave (MetricDetails.tsx:277-289) + Tag
 * handleAssetSave: close the modal, refresh the linked ids and the
 * tab list, and switch to the assets tab when saving from elsewhere.
 */
function handleAssetSave(): void {
  assetModalVisible.value = false;
  void fetchLinkedAssets();
  assetsTabRef.value?.refreshAssets();
  if (activeTab.value !== 'assets') {
    activeTab.value = 'assets';
  }
}

/** Pin MetricDetails onRemoveAsset → onAssetsUpdate → refreshAssets. */
function handleAssetsRemoved(): void {
  void fetchLinkedAssets();
  assetsTabRef.value?.refreshAssets();
}

function handlePreviewOpen(hit: SearchHit): void {
  if (!openSearchHit((to) => router.push(to), hit)) {
    previewAsset.value = hit;
  }
}

/**
 * D-2 batch 5b metric definition save: the widget hands over the JSON
 * Patch ops it diffed from the pin save payload; a thrown failure keeps
 * the edit dialog open with its error alert.
 */
async function onMetricDefinitionSave(ops: JsonPatchOp[]): Promise<void> {
  if (!metric.value?.id) {
    throw new Error(t('crud.loadFailed'));
  }
  await patchMetric(metric.value.id, ops);
  message.success(t('crud.updated'));
  await load();
}

async function onOwnersChange(owners: Array<{ id: string; type: 'user' | 'team' }>): Promise<void> {
  if (!metric.value?.id) {
    return;
  }
  await patchMetric(metric.value.id, ownersPatch(metric.value.owners, owners));
  message.success(t('crud.updated'));
  await load();
}

async function onDomainsChange(domainIds: string[]): Promise<void> {
  if (!metric.value?.id) {
    return;
  }
  await patchMetric(metric.value.id, domainsPatch(metric.value.domains, domainIds));
  message.success(t('crud.updated'));
  await load();
}

async function onCertificationChange(tagFqn?: string): Promise<void> {
  if (!metric.value?.id) {
    return;
  }
  await patchMetric(metric.value.id, certificationPatch(metric.value.certification, tagFqn));
  message.success(t('crud.updated'));
  await load();
}

async function onCustomPropertySave(name: string, value: unknown): Promise<void> {
  if (!metric.value?.id) {
    return;
  }
  const next = { ...(metric.value.extension ?? {}) };
  if (value === undefined) {
    delete next[name];
  } else {
    next[name] = value;
  }
  await patchMetric(metric.value.id, extensionPatch(metric.value.extension, next));
  message.success(t('asset.propsUpdated'));
  await load();
}

const breadcrumbs = computed<EntityBreadcrumb[]>(() => [
  { label: t('metrics.title'), to: { name: 'governance-metrics' } },
  { label: entityLabel(metric.value) || props.fqn },
]);

// C-4 consume side: the selected persona's Metric page replaces these
// tabs (official `getDetailsTabWithNewLabel` — see `useCustomPages.ts`).
// No tab is preserved: every rendered key matches a Metric TabsId
// exactly, so a customization can remove any of them.
const { customizedPage } = useCustomPages('Metric');

const tabs = computed<EntityDetailTab[]>(() =>
  getDetailsTabWithNewLabel(
    (entityDetailTabDefs('metric') ?? []).map((def) => {
      // Pin MetricUtils ASSETS label carries count={assetIds.length};
      // the pill stays hidden until the count is known (undefined).
      const tab: EntityDetailTab = {
        key: def.key,
        label: t(`asset.tabs.${def.labelKey}`),
        testId: `metric-tab-${def.key}`,
      };
      if (def.key === 'assets' && assetCount.value !== undefined) {
        tab.count = assetCount.value;
      }
      return tab;
    }),
    customizedPage.value?.tabs,
  ),
);

// Widget layer (B-8): the widget grid mounts ONLY on this page type's
// widget-layout tab (Metric: overview), and only when the customized
// page has a tab entry resolving to the rendered tab key whose
// official id is that mount tab (`isWidgetLayoutTab`, reading
// layoutAppliesTo — the official GenericTab mount set, one tab per
// page type). The editor saves ALL tabs with layout: [] on the
// non-mount ones, so entry resolution alone would blank every other
// tab; non-mount tabs always keep their existing panels. The grid
// renders the entry's resolved layout, including empty when the entry
// carries no layout. The entry's own id — never the rendered key —
// is passed to the layout resolver, because the official lookup
// matches tab entries by id only (`customizeWidgetLayout.ts`).
// Dispatch-resolvable keys with no branch in this view's widget chains,
// absent on purpose, so their cells stay empty (same disclosure format
// as AssetDetailView; residual R-4): DATA_PRODUCTS — the field is now
// requested and mapped on AssetDetail, but the Metric layout carries no
// DataProducts widget (only Asset wires it, BENCHMARK §15); EXPERTS /
// REVIEWER — this view reads the metric through `fetchAssetDetail`, whose
// AssetDetail shape carries none of these fields, so there is no
// supporting data in the loaded object (the Metric spec carries them;
// the `api/metrics.ts` Metric shape is a different, list-oriented read
// path). LEFT_PANEL is structural, not a missing branch: GenericTab
// renders the panel's children and never offers the panel itself to
// the slot.
function customizedEntryFor(tabKey: string) {
  const entry = findCustomizedTabEntry(customizedPage.value?.tabs, tabKey);
  if (!entry?.id || !isWidgetLayoutTab('Metric', entry.id)) {
    return undefined;
  }
  return entry;
}

function widgetLayoutFor(tabKey: string) {
  const entry = customizedEntryFor(tabKey);
  return entry ? resolveWidgetLayout('Metric', entry.id, customizedPage.value) : [];
}


async function load(): Promise<void> {
  loading.value = true;
  errorMessage.value = '';
  previewAsset.value = undefined;
  linkedAssetIds.value = null;
  linkedAssetsError.value = '';
  try {
    metric.value = await fetchAssetDetail('metric', decodeURIComponent(props.fqn));
    void fetchLinkedAssets();
    const fqn = metric.value.fullyQualifiedName || metric.value.name;
    try {
      const [activityPage, conversationPage] = await Promise.all([
        listEntityActivity('metric', fqn),
        listConversations({ entityLink: toEntityLink('metric', fqn), limit: 20 }),
      ]);
      activity.value = activityPage.data;
      conversations.value = conversationPage.data;
      collaborationError.value = '';
    } catch (error) {
      activity.value = [];
      conversations.value = [];
      collaborationError.value = error instanceof Error ? error.message : t('crud.loadFailed');
    }
    try {
      customProperties.value = await listCustomProperties('metric');
      customPropsError.value = '';
    } catch (error) {
      customProperties.value = [];
      customPropsError.value = error instanceof Error ? error.message : t('crud.loadFailed');
    }
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : t('metrics.loadFailed');
    metric.value = null;
    activity.value = [];
    conversations.value = [];
    customProperties.value = [];
  } finally {
    loading.value = false;
  }
}

async function onDeleteMetric(): Promise<void> {
  if (!metric.value?.id) {
    return;
  }
  const confirmed = await confirmDelete({
    title: t('crud.deleteTitle'),
    content: t('metrics.deleteConfirmWithVariants', { name: entityLabel(metric.value) }),
    okText: t('crud.delete'),
    cancelText: t('crud.cancel'),
  });
  if (!confirmed) {
    return;
  }
  try {
    // A-D5: detail single delete is the same recursive async soft
    // delete as the list bulk delete — recursive=true is passed
    // explicitly, never left to the default.
    await deleteMetricAsync(metric.value.id, true);
    message.success(t('metrics.asyncDeleteSubmitted'));
    await router.push({ name: 'governance-metrics' });
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('crud.deleteFailed'));
  }
}

function openVersions(): void {
  const fqn = metric.value?.fullyQualifiedName;
  const version = metric.value?.version;
  if (!fqn || version === undefined || version === '') {
    return;
  }
  // Official MetricDetailsPage: getVersionPath(METRIC, fqn, currentVersion).
  void router.push({
    name: 'asset-version-detail',
    params: { entityType: 'metric', fqn, version: String(version) },
  });
}

watch(
  () => props.fqn,
  () => {
    void load();
  },
);

onMounted(() => {
  void load();
  void loadGovernanceCatalog()
    .then((loaded) => {
      catalog.value = loaded;
    })
    .catch(() => undefined);
});
</script>

<template>
  <EntityDetailShell
    :title="entityLabel(metric) || props.fqn"
    :name="metric?.name"
    :fqn="metric?.fullyQualifiedName"
    :lead="t('metrics.detailLead')"
    :loading="loading"
    :error="errorMessage"
    :empty="!metric && !loading && !errorMessage"
    :breadcrumbs="breadcrumbs"
    :tabs="metric ? tabs : []"
    v-model:active-tab="activeTab"
  >
    <template #error-action>
      <!-- M-3: restores the SmState retry the shell migration dropped
           (HEAD used SmState + show-retry + @retry="load"). -->
      <Button data-testid="metric-retry" @click="load">{{ t('shared.retry') }}</Button>
    </template>
    <template #actions>
      <Button type="default" data-testid="metric-versions" :disabled="!metric?.id" @click="openVersions">
        {{ t('metrics.versions') }}
      </Button>
      <Button danger data-testid="metric-delete" :disabled="!metric?.id || !canDeleteMetric" @click="onDeleteMetric">
        {{ t('crud.delete') }}
      </Button>
      <!-- B2-G1 pin MetricDetails headerActions (MetricDetails.tsx:
           380-384): the Add Assets entry lives on the page header,
           gated by the collapsed EditAll flag, on every tab; saving
           from it switches to the assets tab. -->
      <Button
        v-if="metric && canEditAssets"
        type="primary"
        data-testid="metric-add-assets"
        @click="handleAddAsset"
      >
        {{ t('label.add-entity', { entity: t('label.asset') }) }}
      </Button>
    </template>
    <template #overview>
      <GenericTab v-if="customizedEntryFor('overview')" :layout="widgetLayoutFor('overview')" page-type="Metric">
        <template #widget="{ contentKey, widget }">
          <div v-if="contentKey === DetailWidgetKeys.DESCRIPTION && metric" data-testid="widget-description">
            <EntityDescriptionCell
              :description="metric.description"
              :entity-name="metric.displayName || metric.name"
              :has-edit-access="canEditDescription"
              :expanded="true"
              :remove-blur="isLargeWidget(widget)"
              :on-description-update="onDescriptionUpdate"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.METRIC_DEFINITION && metric" data-testid="widget-metric-definition">
            <MetricDefinitionWidget
              :metric="metric"
              :can-edit="metricDefinitionCanEdit"
              :on-save="onMetricDefinitionSave"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.OWNERS && metric" data-testid="widget-owners">
            <WidgetOwnersCell
              :owners="metric.owners"
              :options="catalog.owners"
              :has-edit-access="canEditOwners"
              :on-change="onOwnersChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.DOMAIN && metric" data-testid="widget-domain">
            <WidgetDomainCell
              :domains="metric.domains"
              :options="catalog.domains"
              :has-edit-access="canEditDomains"
              :on-change="onDomainsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.TAGS && metric" data-testid="widget-tags">
            <WidgetTagsCell
              tag-type="Classification"
              :tags="metric.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditTags"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.GLOSSARY_TERMS && metric" data-testid="widget-glossary-terms">
            <WidgetTagsCell
              tag-type="Glossary"
              :tags="metric.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditGlossaryTerms"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.TIER && metric" data-testid="widget-tier">
            <WidgetTierCell
              :tags="metric.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditTier"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.CERTIFICATION && metric" data-testid="widget-certification">
            <WidgetCertificationCell
              :certification-tag-fqn="metric.certification?.tagLabel?.tagFQN"
              :options="catalog.tags"
              :has-edit-access="canEditCertification"
              :on-change="onCertificationChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.RELATED_METRICS && metric" data-testid="widget-related-metrics">
            <WidgetRelatedMetricsCell
              :metric="metric"
              :has-edit-access="canEditRelatedMetrics"
              :on-save="onRelatedMetricsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.METRIC_HIERARCHY && metric" data-testid="widget-metric-hierarchy">
            <WidgetMetricHierarchyCell
              :key="hierarchyRefreshKey"
              :metric="metric"
              :can-add-child="canAddChildMetric"
              :on-add-child="onAddChildMetric"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.KNOWLEDGE_ARTICLE && metric?.id" data-testid="widget-knowledge-article">
            <WidgetKnowledgePagesCell :entity-id="metric.id" entity-type="metric" />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.CUSTOM_PROPERTIES" data-testid="widget-custom-properties">
            <AssetCustomPropertiesPanel
              :widget-settings="getCustomPropertiesWidgetSettings(widget?.config)"
              :defs="customProperties"
              :values="metric?.extension || {}"
              :error="customPropsError"
              entity-type="metric"
              :can-view="customPropsCanView"
              :can-edit="canEditCustomProperties"
              :on-property-save="onCustomPropertySave"
            />
          </div>
        </template>
      </GenericTab>
      <Descriptions v-else-if="metric" bordered size="small" data-testid="metric-details">
        <Descriptions.Item :label="t('crud.description')" :span="3">
          <EntityDescriptionCell
            :description="metric.description"
            :entity-name="metric.displayName || metric.name"
            :has-edit-access="canEditDescription"
            :expanded="true"
            :on-description-update="onDescriptionUpdate"
          />
        </Descriptions.Item>
        <Descriptions.Item :span="3">
          <MetricDefinitionWidget
            :metric="metric"
            :can-edit="metricDefinitionCanEdit"
            :on-save="onMetricDefinitionSave"
          />
        </Descriptions.Item>
        <Descriptions.Item :label="t('crud.owners')" :span="3">
          {{ joinRefNames(metric.owners) || '—' }}
        </Descriptions.Item>
        <Descriptions.Item :label="t('governance.domains.title')" :span="3">
          {{ joinRefNames(metric.domains) || '—' }}
        </Descriptions.Item>
      </Descriptions>
    </template>
    <template #lineage>
      <GenericTab v-if="customizedEntryFor('lineage')" :layout="widgetLayoutFor('lineage')" page-type="Metric">
        <template #widget="{ contentKey, widget }">
          <div v-if="contentKey === DetailWidgetKeys.DESCRIPTION && metric" data-testid="widget-description">
            <EntityDescriptionCell
              :description="metric.description"
              :entity-name="metric.displayName || metric.name"
              :has-edit-access="canEditDescription"
              :expanded="true"
              :remove-blur="isLargeWidget(widget)"
              :on-description-update="onDescriptionUpdate"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.METRIC_DEFINITION && metric" data-testid="widget-metric-definition">
            <MetricDefinitionWidget
              :metric="metric"
              :can-edit="metricDefinitionCanEdit"
              :on-save="onMetricDefinitionSave"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.OWNERS && metric" data-testid="widget-owners">
            <WidgetOwnersCell
              :owners="metric.owners"
              :options="catalog.owners"
              :has-edit-access="canEditOwners"
              :on-change="onOwnersChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.DOMAIN && metric" data-testid="widget-domain">
            <WidgetDomainCell
              :domains="metric.domains"
              :options="catalog.domains"
              :has-edit-access="canEditDomains"
              :on-change="onDomainsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.TAGS && metric" data-testid="widget-tags">
            <WidgetTagsCell
              tag-type="Classification"
              :tags="metric.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditTags"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.GLOSSARY_TERMS && metric" data-testid="widget-glossary-terms">
            <WidgetTagsCell
              tag-type="Glossary"
              :tags="metric.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditGlossaryTerms"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.TIER && metric" data-testid="widget-tier">
            <WidgetTierCell
              :tags="metric.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditTier"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.CERTIFICATION && metric" data-testid="widget-certification">
            <WidgetCertificationCell
              :certification-tag-fqn="metric.certification?.tagLabel?.tagFQN"
              :options="catalog.tags"
              :has-edit-access="canEditCertification"
              :on-change="onCertificationChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.RELATED_METRICS && metric" data-testid="widget-related-metrics">
            <WidgetRelatedMetricsCell
              :metric="metric"
              :has-edit-access="canEditRelatedMetrics"
              :on-save="onRelatedMetricsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.METRIC_HIERARCHY && metric" data-testid="widget-metric-hierarchy">
            <WidgetMetricHierarchyCell
              :key="hierarchyRefreshKey"
              :metric="metric"
              :can-add-child="canAddChildMetric"
              :on-add-child="onAddChildMetric"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.KNOWLEDGE_ARTICLE && metric?.id" data-testid="widget-knowledge-article">
            <WidgetKnowledgePagesCell :entity-id="metric.id" entity-type="metric" />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.CUSTOM_PROPERTIES" data-testid="widget-custom-properties">
            <AssetCustomPropertiesPanel
              :widget-settings="getCustomPropertiesWidgetSettings(widget?.config)"
              :defs="customProperties"
              :values="metric?.extension || {}"
              :error="customPropsError"
              entity-type="metric"
              :can-view="customPropsCanView"
              :can-edit="canEditCustomProperties"
              :on-property-save="onCustomPropertySave"
            />
          </div>
        </template>
      </GenericTab>
      <LineageCanvas
        v-else
        entity-type="metric"
        :fqn="metric?.fullyQualifiedName || props.fqn"
        variant="tab"
        :has-edit-access="lineageHasEditAccess"
      />
    </template>
    <template #assets>
      <GenericTab v-if="customizedEntryFor('assets')" :layout="widgetLayoutFor('assets')" page-type="Metric">
        <template #widget="{ contentKey, widget }">
          <div v-if="contentKey === DetailWidgetKeys.DESCRIPTION && metric" data-testid="widget-description">
            <EntityDescriptionCell
              :description="metric.description"
              :entity-name="metric.displayName || metric.name"
              :has-edit-access="canEditDescription"
              :expanded="true"
              :remove-blur="isLargeWidget(widget)"
              :on-description-update="onDescriptionUpdate"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.METRIC_DEFINITION && metric" data-testid="widget-metric-definition">
            <MetricDefinitionWidget
              :metric="metric"
              :can-edit="metricDefinitionCanEdit"
              :on-save="onMetricDefinitionSave"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.OWNERS && metric" data-testid="widget-owners">
            <WidgetOwnersCell
              :owners="metric.owners"
              :options="catalog.owners"
              :has-edit-access="canEditOwners"
              :on-change="onOwnersChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.DOMAIN && metric" data-testid="widget-domain">
            <WidgetDomainCell
              :domains="metric.domains"
              :options="catalog.domains"
              :has-edit-access="canEditDomains"
              :on-change="onDomainsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.TAGS && metric" data-testid="widget-tags">
            <WidgetTagsCell
              tag-type="Classification"
              :tags="metric.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditTags"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.GLOSSARY_TERMS && metric" data-testid="widget-glossary-terms">
            <WidgetTagsCell
              tag-type="Glossary"
              :tags="metric.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditGlossaryTerms"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.TIER && metric" data-testid="widget-tier">
            <WidgetTierCell
              :tags="metric.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditTier"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.CERTIFICATION && metric" data-testid="widget-certification">
            <WidgetCertificationCell
              :certification-tag-fqn="metric.certification?.tagLabel?.tagFQN"
              :options="catalog.tags"
              :has-edit-access="canEditCertification"
              :on-change="onCertificationChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.RELATED_METRICS && metric" data-testid="widget-related-metrics">
            <WidgetRelatedMetricsCell
              :metric="metric"
              :has-edit-access="canEditRelatedMetrics"
              :on-save="onRelatedMetricsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.METRIC_HIERARCHY && metric" data-testid="widget-metric-hierarchy">
            <WidgetMetricHierarchyCell
              :key="hierarchyRefreshKey"
              :metric="metric"
              :can-add-child="canAddChildMetric"
              :on-add-child="onAddChildMetric"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.KNOWLEDGE_ARTICLE && metric?.id" data-testid="widget-knowledge-article">
            <WidgetKnowledgePagesCell :entity-id="metric.id" entity-type="metric" />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.CUSTOM_PROPERTIES" data-testid="widget-custom-properties">
            <AssetCustomPropertiesPanel
              :widget-settings="getCustomPropertiesWidgetSettings(widget?.config)"
              :defs="customProperties"
              :values="metric?.extension || {}"
              :error="customPropsError"
              entity-type="metric"
              :can-view="customPropsCanView"
              :can-edit="canEditCustomProperties"
              :on-property-save="onCustomPropertySave"
            />
          </div>
        </template>
      </GenericTab>
      <div v-else-if="metric" class="metric-assets-tab-wrap" data-testid="metric-assets-tab">
        <div class="metric-assets-tab-list">
          <div v-if="linkedAssetIds === null && linkedAssetsLoading" data-testid="metric-assets-loading">
            <Skeleton :active="true" :paragraph="{ rows: 2 }" />
            <Skeleton :active="true" :paragraph="{ rows: 2 }" />
            <Skeleton :active="true" :paragraph="{ rows: 2 }" />
          </div>
          <div v-else-if="linkedAssetIds === null" class="metric-assets-tab-error" data-testid="metric-assets-error">
            <Empty :description="linkedAssetsError || t('crud.loadFailed')" />
            <Button data-testid="metric-assets-retry" @click="fetchLinkedAssets">{{ t('shared.retry') }}</Button>
          </div>
          <!-- B2-G1: the pin ASSETS tab (MetricAssetsTab + AssetsTabs,
               with the preview panel beside the list in a fixed split —
               the TagDetailView layout; there is no ResizablePanels
               generic in the product). -->
          <AssetsTabs
            v-else
            ref="assetsTabRef"
            :entity-fqn="metric.fullyQualifiedName || metric.name"
            :entity-id="metric.id"
            type="metric"
            :asset-ids="linkedAssetIds"
            :permissions="assetPermissions"
            :asset-count="assetCount"
            :is-summary-panel-open="Boolean(previewAsset)"
            @add-asset="handleAddAsset"
            @asset-click="handleAssetClick"
            @remove-asset="handleAssetsRemoved"
          />
        </div>
        <aside v-if="previewAsset" class="metric-assets-tab-preview" data-testid="metric-asset-preview">
          <div class="metric-assets-tab-preview-head">
            <Button type="text" data-testid="metric-asset-preview-close" @click="previewAsset = undefined">
              {{ t('crud.close') }}
            </Button>
          </div>
          <ExplorePreview :hit="previewAsset" @open="handlePreviewOpen" />
        </aside>
      </div>
      <Empty v-else data-testid="asset-tab-residual" :description="t('asset.tabResidual.assets')" />
    </template>
    <template #activity_feed>
      <GenericTab v-if="customizedEntryFor('activity_feed')" :layout="widgetLayoutFor('activity_feed')" page-type="Metric">
        <template #widget="{ contentKey, widget }">
          <div v-if="contentKey === DetailWidgetKeys.DESCRIPTION && metric" data-testid="widget-description">
            <EntityDescriptionCell
              :description="metric.description"
              :entity-name="metric.displayName || metric.name"
              :has-edit-access="canEditDescription"
              :expanded="true"
              :remove-blur="isLargeWidget(widget)"
              :on-description-update="onDescriptionUpdate"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.METRIC_DEFINITION && metric" data-testid="widget-metric-definition">
            <MetricDefinitionWidget
              :metric="metric"
              :can-edit="metricDefinitionCanEdit"
              :on-save="onMetricDefinitionSave"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.OWNERS && metric" data-testid="widget-owners">
            <WidgetOwnersCell
              :owners="metric.owners"
              :options="catalog.owners"
              :has-edit-access="canEditOwners"
              :on-change="onOwnersChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.DOMAIN && metric" data-testid="widget-domain">
            <WidgetDomainCell
              :domains="metric.domains"
              :options="catalog.domains"
              :has-edit-access="canEditDomains"
              :on-change="onDomainsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.TAGS && metric" data-testid="widget-tags">
            <WidgetTagsCell
              tag-type="Classification"
              :tags="metric.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditTags"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.GLOSSARY_TERMS && metric" data-testid="widget-glossary-terms">
            <WidgetTagsCell
              tag-type="Glossary"
              :tags="metric.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditGlossaryTerms"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.TIER && metric" data-testid="widget-tier">
            <WidgetTierCell
              :tags="metric.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditTier"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.CERTIFICATION && metric" data-testid="widget-certification">
            <WidgetCertificationCell
              :certification-tag-fqn="metric.certification?.tagLabel?.tagFQN"
              :options="catalog.tags"
              :has-edit-access="canEditCertification"
              :on-change="onCertificationChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.RELATED_METRICS && metric" data-testid="widget-related-metrics">
            <WidgetRelatedMetricsCell
              :metric="metric"
              :has-edit-access="canEditRelatedMetrics"
              :on-save="onRelatedMetricsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.METRIC_HIERARCHY && metric" data-testid="widget-metric-hierarchy">
            <WidgetMetricHierarchyCell
              :key="hierarchyRefreshKey"
              :metric="metric"
              :can-add-child="canAddChildMetric"
              :on-add-child="onAddChildMetric"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.KNOWLEDGE_ARTICLE && metric?.id" data-testid="widget-knowledge-article">
            <WidgetKnowledgePagesCell :entity-id="metric.id" entity-type="metric" />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.CUSTOM_PROPERTIES" data-testid="widget-custom-properties">
            <AssetCustomPropertiesPanel
              :widget-settings="getCustomPropertiesWidgetSettings(widget?.config)"
              :defs="customProperties"
              :values="metric?.extension || {}"
              :error="customPropsError"
              entity-type="metric"
              :can-view="customPropsCanView"
              :can-edit="canEditCustomProperties"
              :on-property-save="onCustomPropertySave"
            />
          </div>
        </template>
      </GenericTab>
      <ActivityFeedTab
        v-else
        :active="activeTab === 'activity_feed' || activeTab === 'activity'"
        :activity="activity"
        :conversations="conversations"
        :collaboration-error="collaborationError"
        entity-type="metric"
        :fqn="metric?.fullyQualifiedName || metric?.name || ''"
      />
    </template>
    <template #custom_properties>
      <GenericTab v-if="customizedEntryFor('custom_properties')" :layout="widgetLayoutFor('custom_properties')" page-type="Metric">
        <template #widget="{ contentKey, widget }">
          <div v-if="contentKey === DetailWidgetKeys.DESCRIPTION && metric" data-testid="widget-description">
            <EntityDescriptionCell
              :description="metric.description"
              :entity-name="metric.displayName || metric.name"
              :has-edit-access="canEditDescription"
              :expanded="true"
              :remove-blur="isLargeWidget(widget)"
              :on-description-update="onDescriptionUpdate"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.METRIC_DEFINITION && metric" data-testid="widget-metric-definition">
            <MetricDefinitionWidget
              :metric="metric"
              :can-edit="metricDefinitionCanEdit"
              :on-save="onMetricDefinitionSave"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.OWNERS && metric" data-testid="widget-owners">
            <WidgetOwnersCell
              :owners="metric.owners"
              :options="catalog.owners"
              :has-edit-access="canEditOwners"
              :on-change="onOwnersChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.DOMAIN && metric" data-testid="widget-domain">
            <WidgetDomainCell
              :domains="metric.domains"
              :options="catalog.domains"
              :has-edit-access="canEditDomains"
              :on-change="onDomainsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.TAGS && metric" data-testid="widget-tags">
            <WidgetTagsCell
              tag-type="Classification"
              :tags="metric.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditTags"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.GLOSSARY_TERMS && metric" data-testid="widget-glossary-terms">
            <WidgetTagsCell
              tag-type="Glossary"
              :tags="metric.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditGlossaryTerms"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.TIER && metric" data-testid="widget-tier">
            <WidgetTierCell
              :tags="metric.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditTier"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.CERTIFICATION && metric" data-testid="widget-certification">
            <WidgetCertificationCell
              :certification-tag-fqn="metric.certification?.tagLabel?.tagFQN"
              :options="catalog.tags"
              :has-edit-access="canEditCertification"
              :on-change="onCertificationChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.RELATED_METRICS && metric" data-testid="widget-related-metrics">
            <WidgetRelatedMetricsCell
              :metric="metric"
              :has-edit-access="canEditRelatedMetrics"
              :on-save="onRelatedMetricsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.METRIC_HIERARCHY && metric" data-testid="widget-metric-hierarchy">
            <WidgetMetricHierarchyCell
              :key="hierarchyRefreshKey"
              :metric="metric"
              :can-add-child="canAddChildMetric"
              :on-add-child="onAddChildMetric"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.KNOWLEDGE_ARTICLE && metric?.id" data-testid="widget-knowledge-article">
            <WidgetKnowledgePagesCell :entity-id="metric.id" entity-type="metric" />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.CUSTOM_PROPERTIES" data-testid="widget-custom-properties">
            <AssetCustomPropertiesPanel
              :widget-settings="getCustomPropertiesWidgetSettings(widget?.config)"
              :defs="customProperties"
              :values="metric?.extension || {}"
              :error="customPropsError"
              entity-type="metric"
              :can-view="customPropsCanView"
              :can-edit="canEditCustomProperties"
              :on-property-save="onCustomPropertySave"
            />
          </div>
        </template>
      </GenericTab>
      <AssetCustomPropertiesPanel
        v-else
        :defs="customProperties"
        :values="metric?.extension || {}"
        :error="customPropsError"
        entity-type="metric"
      :can-view="customPropsCanView"
      :can-edit="canEditCustomProperties"
      :on-property-save="onCustomPropertySave"
      />
    </template>
    <MetricCreateDrawer
      v-model:open="createDrawer.open.value"
      :parent-metric-fqn="createDrawer.parentMetricFqn.value"
      @created="onChildMetricCreated"
    />
  </EntityDetailShell>
  <!-- B2-G1 pin MetricDetails renderModals: the asset picker lives at
       page level, OUTSIDE EntityDetailShell (TagDetailView precedent):
       the shell only renders its default slot when there are no tabs,
       so a modal placed inside it never mounts on this five-tab page. -->
  <AssetSelectionModal
    v-if="metric && assetModalVisible"
    :entity-fqn="metric.fullyQualifiedName || metric.name"
    :entity-id="metric.id"
    :open="assetModalVisible"
    type="metric"
    :query-filter="assetModalQueryFilter"
    @cancel="assetModalVisible = false"
    @save="handleAssetSave"
  />
</template>

<style scoped>
.metric-assets-tab-wrap {
  display: flex;
  gap: 16px;
  align-items: flex-start;
}
.metric-assets-tab-list {
  flex: 1 1 auto;
  min-width: 0;
}
.metric-assets-tab-preview {
  flex: 0 0 360px;
  border-left: 1px solid var(--sm-border-color);
  padding-left: 16px;
}
.metric-assets-tab-preview-head {
  display: flex;
  justify-content: flex-end;
}
.metric-assets-tab-error {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 12px;
  padding: 24px 0;
}
</style>
