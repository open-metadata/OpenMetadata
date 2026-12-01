<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
import { computed, defineAsyncComponent, onMounted, reactive, ref, watch } from 'vue';
import { useI18n } from 'vue-i18n';
import { useRouter } from 'vue-router';
import { useAuthStore } from '@/stores/auth';
import {Button, Form, Input, Select, message} from 'ant-design-vue';
import SmTable from '@/components/shared/SmTable.vue';
import SmRichTextEditor from '@/components/shared/SmRichTextEditor.vue';
import EntityDescriptionCell from '@/components/shared/EntityDescriptionCell.vue';
import WidgetCertificationCell from '@/components/shared/widgets/WidgetCertificationCell.vue';
import WidgetDomainCell from '@/components/shared/widgets/WidgetDomainCell.vue';
import WidgetExpertsCell from '@/components/shared/widgets/WidgetExpertsCell.vue';
import WidgetKnowledgePagesCell from '@/components/shared/widgets/WidgetKnowledgePagesCell.vue';
import WidgetOwnersCell from '@/components/shared/widgets/WidgetOwnersCell.vue';
import WidgetReviewerCell from '@/components/shared/widgets/WidgetReviewerCell.vue';
import WidgetTagsCell from '@/components/shared/widgets/WidgetTagsCell.vue';
import WidgetTierCell from '@/components/shared/widgets/WidgetTierCell.vue';
import FormModal from '@/components/shared/FormModal.vue';
import { DetailWidgetKeys } from '@/catalog/detailWidgetDispatch';
import { isDetailWired } from '@/catalog/entityRoutes';
import GenericTab from '@/components/customize/GenericTab.vue';
import { resolveWidgetLayout, isLargeWidget } from '@/composables/customizeWidgetLayout';
import { getCustomPropertiesWidgetSettings } from '@/views/admin/persona/editors/customPropertiesWidgetSettings';
import { findCustomizedTabEntry, getDetailsTabWithNewLabel, useCustomPages } from '@/composables/useCustomPages';
import { isUnconditionalMountTab, isWidgetLayoutTab } from '@/views/admin/persona/editors/customizePageData';
import type { WidgetConfig } from '@/views/admin/persona/editors/customizeTypes';
import { listEntityActivity } from '@/api/activity';
import { listConversations } from '@/api/conversations';
import { listCustomProperties } from '@/api/customProperties';
import {
  addDataProductAssets,
  addDataProductFollower,
  createOrUpdateDataProductFromODPSYaml,
  deleteDataProduct,
  exportDataProductToODPSYaml,
  getDataProduct,
  getDataProductByName,
  importDataProductFromODPSYaml,
  listDataProductAssets,
  patchDataProduct,
  removeDataProductAssets,
  removeDataProductFollower,
  updateDataProduct,
  updateDataProductVotes,
  validateODPSYaml,
} from '@/api/dataProducts';
import { latestGovernanceVersionPath } from '@/api/governanceVersions';
import { getDataProductVersionPath } from '@/catalog/versionPaths';
import { getVoteStatus, type VoteType } from '@/api/votes';
import { useOfficialMarketplaceTab } from '@/composables/useOfficialMarketplaceTab';
import { DataProductTabs } from '@/catalog/marketplaceTabs';
import MarketplaceFollowVote from '@/components/marketplace/MarketplaceFollowVote.vue';
import GovernanceManageMenu, { type GovernanceManageMenuItem } from '@/components/governance/GovernanceManageMenu.vue';
import DataQualityDashboard from '@/features/quality/DataQualityDashboard.vue';
const AssetContractTab = defineAsyncComponent(() => import('@/components/contract/AssetContractTab.vue'));
import type { BulkAssetResult } from '@/api/bulkAssets';
import { usePermissionStore } from '@/stores/permissions';
import type { OperationPermissions } from '@/api/permissions';
import { getDerivedPermissionFlags } from '@/api/permissions';
import { confirmDelete } from '@/features/crud/confirmDelete';
import AddAssetsModal from '@/features/crud/AddAssetsModal.vue';
import ActivityFeedTab from '@/features/activity/ActivityFeedTab.vue';
import AssetCustomPropertiesPanel from '@/features/crud/AssetCustomPropertiesPanel.vue';
import BulkAssetResultPanel from '@/features/crud/BulkAssetResultPanel.vue';
import CustomPropertiesEditModal from '@/features/crud/CustomPropertiesEditModal.vue';
import DataProductPortsPanel from '@/features/crud/DataProductPortsPanel.vue';
import { listDomains } from '@/api/domains';
import EntityDetailShell from '@/features/crud/EntityDetailShell.vue';
import { entityLabel } from '@/features/crud/paging';
import {
  certificationPatch,
  domainsPatch,
  entityRefsPatch,
  extensionPatch,
  ownersPatch,
  tagsPatch,
  type TagLabelInput,
} from '@/governance/assetPatch';
import { loadGovernanceCatalog, type GovernanceCatalog } from '@/governance/catalogOptions';
import { toEntityLink } from '@/quality/entityLink';
import type { EntityBreadcrumb, EntityDetailTab, EntityListColumn } from '@/features/crud/types';
import type { EntityRef } from '@/types/api';
import type { ActivityEvent, Conversation, CustomPropertyDef } from '@/types/collaboration';
import type { DataProduct, Domain } from '@/types/governance';

const props = defineProps<{ id?: string; fqn?: string; tab?: string; subTab?: string }>();
const { t } = useI18n();
const router = useRouter();
const auth = useAuthStore();
const permissionStore = usePermissionStore();
const loading = ref(false);
const errorMessage = ref('');
const product = ref<DataProduct | null>(null);
const domains = ref<Domain[]>([]);
const assets = ref<EntityRef[]>([]);
const { activeTab } = useOfficialMarketplaceTab('dataProduct');
const editOpen = ref(false);
const editKey = ref(0);
const descriptionEditorRef = ref<{ getEditorContent: () => string } | null>(null);
const saving = ref(false);
const ops = ref<OperationPermissions | null>(null);
const activity = ref<ActivityEvent[]>([]);
const conversations = ref<Conversation[]>([]);
const collaborationError = ref('');
const customProperties = ref<CustomPropertyDef[]>([]);
const customPropsError = ref('');
const propsOpen = ref(false);
const propsSaving = ref(false);
const addAssetsOpen = ref(false);
const bulkResult = ref<BulkAssetResult | null>(null);
const removingFqn = ref<string | null>(null);
const editForm = reactive({
  displayName: '',
  description: '',
  domainFqns: [] as string[],
});

const breadcrumbs = computed<EntityBreadcrumb[]>(() => [
  { label: t('nav.marketplace'), to: { name: 'marketplace-overview' } },
  { label: t('governance.dataProducts.title'), to: { name: 'governance-data-products' } },
  { label: entityLabel(product.value) || t('governance.dataProducts.title') },
]);

// C-4 consume side: the selected persona's DataProduct page replaces
// these tabs (official `getDetailsTabWithNewLabel` — see
// `useCustomPages.ts`). No tab is preserved: every rendered key
// resolves to an official DataProduct id, exactly (`assets`) or
// through an alias (`documentation` → `overview`, `activity_feed` →
// `activity`, `custom_properties` → `customProperties`), so a
// customization can remove any of them.
const { customizedPage } = useCustomPages('DataProduct');

const tabs = computed<EntityDetailTab[]>(() =>
  getDetailsTabWithNewLabel(
    [
      { key: DataProductTabs.DOCUMENTATION, label: t('asset.tabs.documentation'), testId: 'data-product-tab-documentation' },
      { key: DataProductTabs.ACTIVITY_FEED, label: t('governance.dataProducts.activityTab'), testId: 'data-product-tab-activity' },
      { key: DataProductTabs.INPUT_OUTPUT_PORTS, label: t('asset.tabs.inputOutputPorts'), testId: 'data-product-tab-input-output-ports' },
      { key: DataProductTabs.ASSETS, label: t('governance.dataProducts.assetsTab'), testId: 'data-product-tab-assets' },
      { key: DataProductTabs.CONTRACT, label: t('asset.tabs.contract'), testId: 'data-product-tab-contract' },
      { key: DataProductTabs.DATA_OBSERVABILITY, label: t('asset.tabs.dataObservability'), testId: 'data-product-tab-data-observability' },
      { key: DataProductTabs.CUSTOM_PROPERTIES, label: t('governance.dataProducts.customPropertiesTab'), testId: 'data-product-tab-custom-properties' },
    ],
    customizedPage.value?.tabs,
  ),
);

// Widget layer (B-8, batch 6 mount-gate convergence): the widget grid
// mounts on this page type's widget-layout tab (DataProduct:
// documentation, rendered by the `overview` slot) — with the default
// layout when no customized page exists (the official
// getLayoutFromCustomizedPage default branch), because the
// documentation tab is an unconditional-mount tab
// (`isUnconditionalMountTab`, verified against pin: the documentation
// default layout's widgets are all dispatched by this view's chains
// and the default panel's rows — description, domains, owners — are
// covered by the grid; the name/fqn rows are shell chrome). When a
// customized page exists, the grid renders the entry's resolved
// layout. The unconditional branch fires only for the mount slot key
// (`overview`): the same function also gates the assets, activity
// and customProperties slots, which keep their fixed panels. The
// editor saves ALL tabs with layout: [] on the non-mount ones, so
// entry resolution alone would blank every other tab; non-mount tabs
// always keep their existing panels. The entry's own id — never the
// rendered key — is passed to the layout resolver, because the
// official lookup matches tab entries by id only
// (`customizeWidgetLayout.ts`).
// Dispatch-resolvable keys with no branch in this view's widget chains,
// absent on purpose, so their cells stay empty (same disclosure format
// as AssetDetailView): DATA_PRODUCTS — the DataProduct spec
// (`entity/domains/dataProduct.json`) carries no such field (the entity
// IS a data product). LEFT_PANEL is structural, not a missing branch:
// GenericTab renders the panel's children and never offers the panel
// itself to the slot.
function widgetLayoutFor(tabKey: string): WidgetConfig[] | null {
  const entry = findCustomizedTabEntry(customizedPage.value?.tabs, tabKey);
  // Batch 6 mount-gate convergence: the official tab id for this slot
  // (the entry's id when customized, the mount tab id otherwise).
  const tabId = entry?.id ?? 'documentation';
  // A flipped mount tab mounts the grid with the default layout when
  // no customized entry exists (official getLayoutFromCustomizedPage
  // default branch); an unflipped tab keeps the legacy default pane.
  // Only the mount slot may take the unconditional branch — this
  // function also gates the non-mount slots, and without the slot
  // check every tab would mount the documentation default grid when
  // no entry exists.
  if (!entry && (tabKey !== 'documentation' || !isUnconditionalMountTab('DataProduct', tabId))) {
    return null;
  }
  if (entry && (!entry.id || !isWidgetLayoutTab('DataProduct', entry.id))) {
    return null;
  }
  return resolveWidgetLayout('DataProduct', tabId, customizedPage.value);
}

/**
 * D-4 derived flags (official getDerivedPermissionFlags, DescriptionWidget
 * shape): the entity's `deleted` gates every Edit* flag.
 */
const productFlags = computed(() =>
  getDerivedPermissionFlags(ops.value ?? {}, product.value?.deleted === true),
);

/**
 * P1 both lines for asset writes: the server authorizes EDIT_ALL on the
 * data product for assets/add|remove, and isAdminUser ORs in on top. A
 * failed or missing permission fetch denies (fail-closed). Field-level
 * EditAll is read through the derivation now, not raw.
 */
const canEditAssets = computed(
  () => permissionStore.isAdminUser || productFlags.value.canEditAll,
);
const canEditDescription = computed(() => productFlags.value.canEditDescription);
const canEditCustomFields = computed(() => productFlags.value.canEditCustomFields);
/**
 * D-4 header gates (pin DataAssetsHeader): the edit modal writes
 * displayName/description/domains, so it is the OR of those field flags;
 * delete is the soft-delete action, so it additionally requires
 * !deleted. The P1 admin line ORs in on top of both.
 */
const canEditProduct = computed(
  () =>
    permissionStore.isAdminUser ||
    productFlags.value.canEditDescription ||
    productFlags.value.canEditDisplayName ||
    productFlags.value.can('EditDomains'),
);
const canDeleteProduct = computed(
  () =>
    product.value?.deleted !== true &&
    (permissionStore.isAdminUser || productFlags.value.canDelete),
);
/** Custom-properties read gate: null while the permission fetch is still resolving. */
const customPropsCanView = computed<boolean | null>(() =>
  loading.value ? null : ops.value ? productFlags.value.canViewCustomFields : false,
);

/**
 * D-2 batch 2 widget-cell gates (P1 dual line): each action gate ORs
 * `isAdminUser` with the derived flag — never only one. `can('…')`
 * covers operations with no named `canEdit*` flag (EditReviewers,
 * EditCertification).
 */
const catalog = ref<GovernanceCatalog>({ owners: [], tags: [], domains: [] });
const canEditTags = computed(() => permissionStore.isAdminUser || productFlags.value.canEditTags);
const canEditGlossaryTerms = computed(
  () => permissionStore.isAdminUser || productFlags.value.canEditGlossaryTerms,
);
const canEditOwners = computed(() => permissionStore.isAdminUser || productFlags.value.canEditOwners);
const canEditDomains = computed(() => permissionStore.isAdminUser || productFlags.value.canEditDomains);
const canEditTier = computed(() => permissionStore.isAdminUser || productFlags.value.canEditTier);
const canEditReviewers = computed(
  () => permissionStore.isAdminUser || productFlags.value.can('EditReviewers'),
);
const canEditCertification = computed(
  () => permissionStore.isAdminUser || productFlags.value.can('EditCertification'),
);
const canEditCustomProperties = computed(
  () => permissionStore.isAdminUser || productFlags.value.canEditCustomFields,
);

const assetColumns = computed<EntityListColumn[]>(() => [
  { title: t('crud.name'), dataIndex: 'name', key: 'name' },
  { title: t('crud.type'), dataIndex: 'type', key: 'type', width: 140 },
  { title: t('crud.fqn'), dataIndex: 'fullyQualifiedName', key: 'fullyQualifiedName' },
  { title: '', key: 'actions', width: 110 },
]);

async function load(): Promise<void> {
  loading.value = true;
  errorMessage.value = '';
  try {
    const lookup = (props.fqn || '').trim() || (props.id || '').trim();
    if (!lookup) {
      throw new Error('Missing data product');
    }
    product.value = props.fqn
      ? await getDataProductByName(props.fqn)
      : await getDataProduct(lookup);
    const fqn = product.value.fullyQualifiedName || product.value.name;
    ops.value = fqn
      ? await permissionStore.getEntityPermissionByFqn('dataProduct', fqn).catch(() => null)
      : null;
    try {
      assets.value = (await listDataProductAssets(product.value.id, 50)).data;
    } catch {
      assets.value = [];
    }
    try {
      const [activityPage, conversationPage] = await Promise.all([
        listEntityActivity('dataProduct', fqn),
        listConversations({ entityLink: toEntityLink('dataProduct', fqn), limit: 20 }),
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
      customProperties.value = await listCustomProperties('dataProduct');
      customPropsError.value = '';
    } catch (error) {
      customProperties.value = [];
      customPropsError.value = error instanceof Error ? error.message : t('crud.loadFailed');
    }
  } catch (error) {
    product.value = null;
    assets.value = [];
    ops.value = null;
    errorMessage.value = error instanceof Error ? error.message : t('crud.loadFailed');
  } finally {
    loading.value = false;
  }
}

async function onConfirmAddAssets(selected: EntityRef[]): Promise<void> {
  if (!product.value) {
    return;
  }
  const fqn = product.value.fullyQualifiedName || product.value.name;
  try {
    bulkResult.value = await addDataProductAssets(fqn, selected);
    addAssetsOpen.value = false;
    message.success(t('governance.dataProducts.assetsUpdated'));
    await load();
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('crud.updateFailed'));
  }
}

async function onRemoveAsset(asset: EntityRef): Promise<void> {
  if (!product.value) {
    return;
  }
  const confirmed = await confirmDelete({
    title: t('crud.deleteTitle'),
    content: t('governance.dataProducts.removeAssetConfirm', {
      name: asset.displayName || asset.name,
    }),
    okText: t('crud.delete'),
    cancelText: t('crud.cancel'),
  });
  if (!confirmed) {
    return;
  }
  const fqn = product.value.fullyQualifiedName || product.value.name;
  removingFqn.value = asset.fullyQualifiedName || asset.name;
  try {
    bulkResult.value = await removeDataProductAssets(fqn, [asset]);
    message.success(t('governance.dataProducts.assetsUpdated'));
    await load();
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('crud.updateFailed'));
  } finally {
    removingFqn.value = null;
  }
}

async function onSaveCustomProperties(next: Record<string, unknown>): Promise<void> {
  if (!product.value) {
    return;
  }
  propsSaving.value = true;
  try {
    await patchDataProduct(
      product.value.id,
      extensionPatch(product.value.extension, next),
    );
    propsOpen.value = false;
    message.success(t('asset.propsUpdated'));
    await load();
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('asset.updateFailed'));
  } finally {
    propsSaving.value = false;
  }
}

async function onDeleteDataProduct(): Promise<void> {
  if (!product.value) {
    return;
  }
  const confirmed = await confirmDelete({
    title: t('crud.deleteTitle'),
    content: t('crud.deleteConfirm', { name: product.value.displayName || product.value.name }),
    okText: t('crud.delete'),
    cancelText: t('crud.cancel'),
  });
  if (!confirmed) {
    return;
  }
  try {
    await deleteDataProduct(product.value.id);
    message.success(t('crud.deletedName', { name: product.value.displayName || product.value.name }));
    await router.push({ name: 'governance-data-products' });
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('crud.deleteFailed'));
  }
}

function openEdit(): void {
  if (!product.value) {
    return;
  }
  editForm.displayName = product.value.displayName || '';
  editForm.description = product.value.description || '';
  editForm.domainFqns = product.value.domains
    .map((item) => item.fullyQualifiedName || item.name)
    .filter(Boolean);
  // Rebuild the rich-text editor so it opens on the current description.
  editKey.value += 1;
  editOpen.value = true;
}

async function onSave(): Promise<void> {
  if (!product.value) {
    return;
  }
  saving.value = true;
  try {
    await updateDataProduct({
      name: product.value.name,
      description: descriptionEditorRef.value?.getEditorContent()?.trim() ?? editForm.description.trim(),
      displayName: editForm.displayName.trim() || undefined,
      domains: editForm.domainFqns,
    });
    editOpen.value = false;
    message.success(t('governance.dataProducts.updated'));
    await load();
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('crud.updateFailed'));
  } finally {
    saving.value = false;
  }
}

/**
 * D-3 description-cell save: the same full-body PUT as onSave, built
 * from the loaded entity (not the edit form, which is only populated
 * while the page modal is open). Throws on failure so the cell keeps
 * its editor open.
 */
async function onDescriptionUpdate(description: string): Promise<void> {
  if (!product.value) {
    return;
  }
  await updateDataProduct({
    name: product.value.name,
    description,
    displayName: product.value.displayName || undefined,
    domains: product.value.domains
      .map((item) => item.fullyQualifiedName || item.name)
      .filter(Boolean),
  });
  message.success(t('governance.dataProducts.updated'));
  await load();
}

/**
 * D-2 batch 2 widget-cell saves: each is one field's JSON Patch
 * (governance saves go through PATCH, not the full PUT — the
 * CreateDataProductRequest body does not carry these fields, so a PUT
 * would drop them). Each throws on failure so the cell keeps its
 * editor open.
 */
async function onTagsChange(tags: TagLabelInput[]): Promise<void> {
  if (!product.value) {
    return;
  }
  await patchDataProduct(product.value.id, tagsPatch(product.value.tags, tags));
  message.success(t('governance.dataProducts.updated'));
  await load();
}

async function onOwnersChange(owners: Array<{ id: string; type: 'user' | 'team' }>): Promise<void> {
  if (!product.value) {
    return;
  }
  await patchDataProduct(product.value.id, ownersPatch(product.value.owners, owners));
  message.success(t('governance.dataProducts.updated'));
  await load();
}

async function onExpertsChange(experts: Array<{ id: string; type: 'user' | 'team' }>): Promise<void> {
  if (!product.value) {
    return;
  }
  await patchDataProduct(product.value.id, entityRefsPatch('/experts', product.value.experts, experts));
  message.success(t('governance.dataProducts.updated'));
  await load();
}

async function onReviewersChange(reviewers: Array<{ id: string; type: 'user' | 'team' }>): Promise<void> {
  if (!product.value) {
    return;
  }
  await patchDataProduct(product.value.id, entityRefsPatch('/reviewers', product.value.reviewers, reviewers));
  message.success(t('governance.dataProducts.updated'));
  await load();
}

async function onDomainsChange(domainIds: string[]): Promise<void> {
  if (!product.value) {
    return;
  }
  await patchDataProduct(product.value.id, domainsPatch(product.value.domains, domainIds));
  message.success(t('governance.dataProducts.updated'));
  await load();
}

async function onCertificationChange(tagFqn?: string): Promise<void> {
  if (!product.value) {
    return;
  }
  await patchDataProduct(product.value.id, certificationPatch(product.value.certification, tagFqn));
  message.success(t('governance.dataProducts.updated'));
  await load();
}

async function onCustomPropertySave(name: string, value: unknown): Promise<void> {
  if (!product.value) {
    return;
  }
  const next = { ...(product.value.extension ?? {}) };
  if (value === undefined) {
    delete next[name];
  } else {
    next[name] = value;
  }
  await patchDataProduct(product.value.id, extensionPatch(product.value.extension, next));
  message.success(t('asset.propsUpdated'));
  await load();
}

function openAsset(asset: EntityRef): void {
  const entityType = asset.type || '';
  const fqn = asset.fullyQualifiedName || asset.name;
  if (!isDetailWired(entityType) || !fqn) {
    return;
  }
  void router.push({ name: 'asset', params: { entityType, fqn } });
}


const currentUserId = computed(() => auth.user?.id || '');
const followers = computed(() => product.value?.followers ?? []);
const isFollowing = computed(
  () => Boolean(currentUserId.value) && followers.value.some((follower) => follower.id === currentUserId.value),
);
const voteStatus = computed(() => getVoteStatus(currentUserId.value, product.value?.votes));
const followLoading = ref(false);
const voteLoading = ref(false);

async function onToggleFollow(): Promise<void> {
  if (!product.value?.id || !currentUserId.value) {
    return;
  }
  followLoading.value = true;
  try {
    if (isFollowing.value) {
      await removeDataProductFollower(product.value.id, currentUserId.value);
    } else {
      await addDataProductFollower(product.value.id, currentUserId.value);
    }
    await load();
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('asset.followFailed'));
  } finally {
    followLoading.value = false;
  }
}

async function onToggleVote(direction: 'votedUp' | 'votedDown'): Promise<void> {
  if (!product.value?.id || !currentUserId.value) {
    return;
  }
  voteLoading.value = true;
  try {
    const next: VoteType = voteStatus.value === direction ? 'unVoted' : direction;
    await updateDataProductVotes(product.value.id, next);
    await load();
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('asset.voteFailed'));
  } finally {
    voteLoading.value = false;
  }
}

async function onOpenVersions(): Promise<void> {
  const fqn = product.value?.fullyQualifiedName || product.value?.name;
  const targetId = product.value?.id;
  if (!fqn || !targetId) {
    return;
  }
  const path = await latestGovernanceVersionPath('dataProduct', targetId, (version) => getDataProductVersionPath(fqn, version));
  if (path) {
    await router.push(path);
  }
}

const styleOpen = ref(false);
const styleForm = reactive({ iconURL: '', color: '' });
function openStyle(): void {
  styleForm.iconURL = product.value?.style?.iconURL || '';
  styleForm.color = product.value?.style?.color || '';
  styleOpen.value = true;
}
async function onSaveStyle(): Promise<void> {
  if (!product.value) {
    return;
  }
  try {
    await updateDataProduct({
      name: product.value.name,
      description: product.value.description || '',
      domains: (product.value.domains ?? []).map((d) => d.fullyQualifiedName || d.name).filter(Boolean) as string[],
      displayName: product.value.displayName,
      style: {
        iconURL: styleForm.iconURL.trim() || undefined,
        color: styleForm.color.trim() || undefined,
        coverImage: product.value.style?.coverImage,
        coverImagePosition: product.value.style?.coverImagePosition,
      },
    });
    styleOpen.value = false;
    await load();
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('server.unexpected-error'));
  }
}

const odpsOpen = ref(false);
const odpsYaml = ref('');
const odpsSaving = ref(false);
const odpsMode = ref<'import' | 'upsert'>('import');
const odpsMessage = ref('');

function openOdpsImport(): void {
  odpsYaml.value = '';
  odpsMessage.value = '';
  odpsMode.value = 'import';
  odpsOpen.value = true;
}

async function onExportOdps(): Promise<void> {
  if (!product.value?.id) {
    return;
  }
  try {
    const yaml = await exportDataProductToODPSYaml(product.value.id);
    const blob = new Blob([yaml], { type: 'application/yaml' });
    const url = URL.createObjectURL(blob);
    const link = document.createElement('a');
    link.href = url;
    link.download = `${product.value.name || 'data-product'}.odps.yaml`;
    link.click();
    URL.revokeObjectURL(url);
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('crud.loadFailed'));
  }
}

async function onSubmitOdps(): Promise<void> {
  const yamlContent = odpsYaml.value.trim();
  if (!yamlContent) {
    return;
  }
  odpsSaving.value = true;
  odpsMessage.value = '';
  try {
    const validation = await validateODPSYaml(yamlContent);
    if (validation && validation.valid === false) {
      odpsMessage.value = t('governance.dataProducts.odpsInvalid');
      return;
    }
    const domainFqn = product.value?.domains?.[0]?.fullyQualifiedName;
    if (odpsMode.value === 'upsert') {
      await createOrUpdateDataProductFromODPSYaml(yamlContent, 'merge', domainFqn);
    } else {
      await importDataProductFromODPSYaml(yamlContent, domainFqn);
    }
    odpsOpen.value = false;
    await load();
    message.success(t('governance.dataProducts.odpsImported'));
  } catch (error) {
    odpsMessage.value = error instanceof Error ? error.message : t('server.unexpected-error');
  } finally {
    odpsSaving.value = false;
  }
}

const manageItems = computed<GovernanceManageMenuItem[]>(() => {
  const items: GovernanceManageMenuItem[] = [];
  if (canEditProduct.value) {
    items.push({ key: 'rename', id: 'edit-data-product', name: t('label.rename'), onClick: () => openEdit() });
    items.push({ key: 'style', id: 'style-data-product', name: t('label.style'), onClick: () => openStyle() });
    items.push({ key: 'odps-import', id: 'odps-import', name: t('governance.dataProducts.odpsImport'), onClick: () => openOdpsImport() });
    items.push({ key: 'odps-export', id: 'odps-export', name: t('governance.dataProducts.odpsExport'), onClick: () => { void onExportOdps(); } });
  }
  if (canDeleteProduct.value) {
    items.push({
      key: 'delete',
      id: 'delete-data-product',
      name: t('crud.delete'),
      danger: true,
      onClick: () => { void onDeleteDataProduct(); },
    });
  }
  return items;
});

const productDqInitialFilters = computed(() =>
  product.value?.fullyQualifiedName ? { dataProductFqns: [product.value.fullyQualifiedName] } : undefined,
);


watch(
  () => [props.fqn, props.id],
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
  void listDomains({ limit: 100 })
    .then((page) => {
      domains.value = page.data;
    })
    .catch(() => undefined);
});
</script>

<template>
  <EntityDetailShell
    :title="entityLabel(product) || t('governance.dataProducts.title')"
    :name="product?.name"
    :fqn="product?.fullyQualifiedName"
    :lead="t('governance.dataProducts.lead')"
    :loading="loading"
    :error="errorMessage"
    :empty="!product && !loading && !errorMessage"
    :breadcrumbs="breadcrumbs"
    :tabs="product ? tabs : []"
    v-model:active-tab="activeTab"
  >
    <template #actions>
      <MarketplaceFollowVote
        v-if="product"
        :is-following="isFollowing"
        :follow-loading="followLoading"
        :follow-disabled="!product?.id || !currentUserId"
        :vote-status="voteStatus"
        :vote-loading="voteLoading"
        :vote-disabled="!product?.id || !currentUserId"
        :up-votes="product.votes?.upVotes ?? 0"
        :down-votes="product.votes?.downVotes ?? 0"
        @toggle-follow="onToggleFollow"
        @toggle-vote="onToggleVote"
      />
      <Button data-testid="data-product-versions" :disabled="!product" @click="onOpenVersions">{{ t('governance.versions.openVersions') }}</Button>
      <GovernanceManageMenu :items="manageItems" :entity-label="t('label.data-product')" />
    </template>
    <template #documentation>
      <GenericTab v-if="widgetLayoutFor('documentation') !== null" :layout="widgetLayoutFor('documentation') ?? []" page-type="DataProduct">
        <template #widget="{ contentKey, widget }">
          <div v-if="contentKey === DetailWidgetKeys.DESCRIPTION && product" data-testid="widget-description">
            <EntityDescriptionCell
              :remove-blur="isLargeWidget(widget)"
              :description="product.description"
              :entity-name="product.displayName || product.name"
              :has-edit-access="canEditDescription"
              :on-description-update="onDescriptionUpdate"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.DOMAIN && product" data-testid="widget-domain">
            <WidgetDomainCell
              :domains="product.domains"
              :options="domains"
              :asset-count="assets.length"
              :has-edit-access="canEditDomains"
              :on-change="onDomainsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.OWNERS && product" data-testid="widget-owners">
            <WidgetOwnersCell
              :owners="product.owners"
              :options="catalog.owners"
              :has-edit-access="canEditOwners"
              :on-change="onOwnersChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.EXPERTS && product" data-testid="widget-experts">
            <WidgetExpertsCell
              :experts="product.experts"
              :options="catalog.owners"
              :has-edit-access="canEditOwners"
              :on-change="onExpertsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.REVIEWER && product" data-testid="widget-reviewer">
            <WidgetReviewerCell
              :reviewers="product.reviewers"
              :options="catalog.owners"
              :has-edit-access="canEditReviewers"
              :on-change="onReviewersChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.TAGS && product" data-testid="widget-tags">
            <WidgetTagsCell
              tag-type="Classification"
              :tags="product.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditTags"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.GLOSSARY_TERMS && product" data-testid="widget-glossary-terms">
            <WidgetTagsCell
              tag-type="Glossary"
              :tags="product.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditGlossaryTerms"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.TIER && product" data-testid="widget-tier">
            <WidgetTierCell
              :tags="product.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditTier"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.CERTIFICATION && product" data-testid="widget-certification">
            <WidgetCertificationCell
              :certification-tag-fqn="product.certification?.tagLabel?.tagFQN"
              :options="catalog.tags"
              :has-edit-access="canEditCertification"
              :on-change="onCertificationChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.KNOWLEDGE_ARTICLE && product?.id" data-testid="widget-knowledge-article">
            <WidgetKnowledgePagesCell :entity-id="product.id" entity-type="dataProduct" />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.CUSTOM_PROPERTIES" data-testid="widget-custom-properties">
            <AssetCustomPropertiesPanel
              :widget-settings="getCustomPropertiesWidgetSettings(widget?.config)"
              :defs="customProperties"
              :values="product?.extension || {}"
              :error="customPropsError"
              entity-type="dataProduct"
              :can-view="customPropsCanView"
              :can-edit="canEditCustomProperties"
              :on-property-save="onCustomPropertySave"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.KNOWLEDGE_ARTICLE && product" data-testid="widget-knowledge-pages">
            <WidgetKnowledgePagesCell :entity-id="product.id" entity-type="dataProduct" />
          </div>
        </template>
      </GenericTab>
    </template>
    <template #assets>
      <GenericTab v-if="widgetLayoutFor('assets') !== null" :layout="widgetLayoutFor('assets') ?? []" page-type="DataProduct">
        <template #widget="{ contentKey, widget }">
          <div v-if="contentKey === DetailWidgetKeys.DESCRIPTION && product" data-testid="widget-description">
            <EntityDescriptionCell
              :remove-blur="isLargeWidget(widget)"
              :description="product.description"
              :entity-name="product.displayName || product.name"
              :has-edit-access="canEditDescription"
              :on-description-update="onDescriptionUpdate"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.DOMAIN && product" data-testid="widget-domain">
            <WidgetDomainCell
              :domains="product.domains"
              :options="domains"
              :asset-count="assets.length"
              :has-edit-access="canEditDomains"
              :on-change="onDomainsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.OWNERS && product" data-testid="widget-owners">
            <WidgetOwnersCell
              :owners="product.owners"
              :options="catalog.owners"
              :has-edit-access="canEditOwners"
              :on-change="onOwnersChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.EXPERTS && product" data-testid="widget-experts">
            <WidgetExpertsCell
              :experts="product.experts"
              :options="catalog.owners"
              :has-edit-access="canEditOwners"
              :on-change="onExpertsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.REVIEWER && product" data-testid="widget-reviewer">
            <WidgetReviewerCell
              :reviewers="product.reviewers"
              :options="catalog.owners"
              :has-edit-access="canEditReviewers"
              :on-change="onReviewersChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.TAGS && product" data-testid="widget-tags">
            <WidgetTagsCell
              tag-type="Classification"
              :tags="product.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditTags"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.GLOSSARY_TERMS && product" data-testid="widget-glossary-terms">
            <WidgetTagsCell
              tag-type="Glossary"
              :tags="product.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditGlossaryTerms"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.TIER && product" data-testid="widget-tier">
            <WidgetTierCell
              :tags="product.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditTier"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.CERTIFICATION && product" data-testid="widget-certification">
            <WidgetCertificationCell
              :certification-tag-fqn="product.certification?.tagLabel?.tagFQN"
              :options="catalog.tags"
              :has-edit-access="canEditCertification"
              :on-change="onCertificationChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.KNOWLEDGE_ARTICLE && product?.id" data-testid="widget-knowledge-article">
            <WidgetKnowledgePagesCell :entity-id="product.id" entity-type="dataProduct" />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.CUSTOM_PROPERTIES" data-testid="widget-custom-properties">
            <AssetCustomPropertiesPanel
              :widget-settings="getCustomPropertiesWidgetSettings(widget?.config)"
              :defs="customProperties"
              :values="product?.extension || {}"
              :error="customPropsError"
              entity-type="dataProduct"
              :can-view="customPropsCanView"
              :can-edit="canEditCustomProperties"
              :on-property-save="onCustomPropertySave"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.KNOWLEDGE_ARTICLE && product" data-testid="widget-knowledge-pages">
            <WidgetKnowledgePagesCell :entity-id="product.id" entity-type="dataProduct" />
          </div>
        </template>
      </GenericTab>
      <template v-else>
      <div style="margin-bottom: 12px">
        <Button
          type="primary"
          data-testid="add-data-product-assets"
          :disabled="!product || !canEditAssets"
          @click="addAssetsOpen = true"
        >
          {{ t('governance.dataProducts.addAssets') }}
        </Button>
      </div>
      <BulkAssetResultPanel v-if="bulkResult" :result="bulkResult" />
      <SmTable row-key="id" :columns="assetColumns" :data-source="assets" :pagination="false" size="small">
        <template #bodyCell="{ column, record }">
          <template v-if="column.key === 'name'">
            <a
              v-if="isDetailWired((record as EntityRef).type || '') && (record as EntityRef).fullyQualifiedName"
              href="#"
              @click.prevent="openAsset(record as EntityRef)"
            >
              {{ entityLabel(record as EntityRef) }}
            </a>
            <span v-else>{{ entityLabel(record as EntityRef) }}</span>
          </template>
          <template v-else-if="column.key === 'actions'">
            <Button
              danger
              size="small"
              :data-testid="`remove-asset-${(record as EntityRef).id}`"
              :disabled="!canEditAssets || removingFqn === ((record as EntityRef).fullyQualifiedName || (record as EntityRef).name)"
              :loading="removingFqn === ((record as EntityRef).fullyQualifiedName || (record as EntityRef).name)"
              @click="onRemoveAsset(record as EntityRef)"
            >
              {{ t('crud.delete') }}
            </Button>
          </template>
        </template>
      </SmTable>
      <p v-if="!assets.length" class="entity-detail__tab-lead">{{ t('governance.dataProducts.noAssets') }}</p>
      </template>
    </template>
    <template #activity_feed>
      <GenericTab v-if="widgetLayoutFor('activity_feed') !== null" :layout="widgetLayoutFor('activity_feed') ?? []" page-type="DataProduct">
        <template #widget="{ contentKey, widget }">
          <div v-if="contentKey === DetailWidgetKeys.DESCRIPTION && product" data-testid="widget-description">
            <EntityDescriptionCell
              :remove-blur="isLargeWidget(widget)"
              :description="product.description"
              :entity-name="product.displayName || product.name"
              :has-edit-access="canEditDescription"
              :on-description-update="onDescriptionUpdate"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.DOMAIN && product" data-testid="widget-domain">
            <WidgetDomainCell
              :domains="product.domains"
              :options="domains"
              :asset-count="assets.length"
              :has-edit-access="canEditDomains"
              :on-change="onDomainsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.OWNERS && product" data-testid="widget-owners">
            <WidgetOwnersCell
              :owners="product.owners"
              :options="catalog.owners"
              :has-edit-access="canEditOwners"
              :on-change="onOwnersChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.EXPERTS && product" data-testid="widget-experts">
            <WidgetExpertsCell
              :experts="product.experts"
              :options="catalog.owners"
              :has-edit-access="canEditOwners"
              :on-change="onExpertsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.REVIEWER && product" data-testid="widget-reviewer">
            <WidgetReviewerCell
              :reviewers="product.reviewers"
              :options="catalog.owners"
              :has-edit-access="canEditReviewers"
              :on-change="onReviewersChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.TAGS && product" data-testid="widget-tags">
            <WidgetTagsCell
              tag-type="Classification"
              :tags="product.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditTags"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.GLOSSARY_TERMS && product" data-testid="widget-glossary-terms">
            <WidgetTagsCell
              tag-type="Glossary"
              :tags="product.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditGlossaryTerms"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.TIER && product" data-testid="widget-tier">
            <WidgetTierCell
              :tags="product.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditTier"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.CERTIFICATION && product" data-testid="widget-certification">
            <WidgetCertificationCell
              :certification-tag-fqn="product.certification?.tagLabel?.tagFQN"
              :options="catalog.tags"
              :has-edit-access="canEditCertification"
              :on-change="onCertificationChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.KNOWLEDGE_ARTICLE && product?.id" data-testid="widget-knowledge-article">
            <WidgetKnowledgePagesCell :entity-id="product.id" entity-type="dataProduct" />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.CUSTOM_PROPERTIES" data-testid="widget-custom-properties">
            <AssetCustomPropertiesPanel
              :widget-settings="getCustomPropertiesWidgetSettings(widget?.config)"
              :defs="customProperties"
              :values="product?.extension || {}"
              :error="customPropsError"
              entity-type="dataProduct"
              :can-view="customPropsCanView"
              :can-edit="canEditCustomProperties"
              :on-property-save="onCustomPropertySave"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.KNOWLEDGE_ARTICLE && product" data-testid="widget-knowledge-pages">
            <WidgetKnowledgePagesCell :entity-id="product.id" entity-type="dataProduct" />
          </div>
        </template>
      </GenericTab>
      <ActivityFeedTab
        v-else
        :active="activeTab === 'activity_feed' || activeTab === 'activity'"
        :activity="activity"
        :conversations="conversations"
        :collaboration-error="collaborationError"
        entity-type="dataProduct"
        :fqn="product?.fullyQualifiedName || product?.name || ''"
      />
    </template>
    <template #input_output_ports>
      <!-- Q-TAB-4 item 3 (host lane): no widget-grid branch — the ports
           tab id is not a widget-layout tab for DataProduct
           (customizePageData.ts:246, layoutAppliesTo: documentation
           only), so the fixed panel always renders. -->
      <DataProductPortsPanel
        v-if="product"
        :fqn="product.fullyQualifiedName || product.name"
        :product-name="product.displayName || product.name"
        :can-edit="canEditAssets"
        :product="product"
        :asset-count="assets.length"
      />
    </template>
    <template #custom_properties>
      <GenericTab v-if="widgetLayoutFor('custom_properties') !== null" :layout="widgetLayoutFor('custom_properties') ?? []" page-type="DataProduct">
        <template #widget="{ contentKey, widget }">
          <div v-if="contentKey === DetailWidgetKeys.DESCRIPTION && product" data-testid="widget-description">
            <EntityDescriptionCell
              :remove-blur="isLargeWidget(widget)"
              :description="product.description"
              :entity-name="product.displayName || product.name"
              :has-edit-access="canEditDescription"
              :on-description-update="onDescriptionUpdate"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.DOMAIN && product" data-testid="widget-domain">
            <WidgetDomainCell
              :domains="product.domains"
              :options="domains"
              :asset-count="assets.length"
              :has-edit-access="canEditDomains"
              :on-change="onDomainsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.OWNERS && product" data-testid="widget-owners">
            <WidgetOwnersCell
              :owners="product.owners"
              :options="catalog.owners"
              :has-edit-access="canEditOwners"
              :on-change="onOwnersChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.EXPERTS && product" data-testid="widget-experts">
            <WidgetExpertsCell
              :experts="product.experts"
              :options="catalog.owners"
              :has-edit-access="canEditOwners"
              :on-change="onExpertsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.REVIEWER && product" data-testid="widget-reviewer">
            <WidgetReviewerCell
              :reviewers="product.reviewers"
              :options="catalog.owners"
              :has-edit-access="canEditReviewers"
              :on-change="onReviewersChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.TAGS && product" data-testid="widget-tags">
            <WidgetTagsCell
              tag-type="Classification"
              :tags="product.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditTags"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.GLOSSARY_TERMS && product" data-testid="widget-glossary-terms">
            <WidgetTagsCell
              tag-type="Glossary"
              :tags="product.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditGlossaryTerms"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.TIER && product" data-testid="widget-tier">
            <WidgetTierCell
              :tags="product.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditTier"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.CERTIFICATION && product" data-testid="widget-certification">
            <WidgetCertificationCell
              :certification-tag-fqn="product.certification?.tagLabel?.tagFQN"
              :options="catalog.tags"
              :has-edit-access="canEditCertification"
              :on-change="onCertificationChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.KNOWLEDGE_ARTICLE && product?.id" data-testid="widget-knowledge-article">
            <WidgetKnowledgePagesCell :entity-id="product.id" entity-type="dataProduct" />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.CUSTOM_PROPERTIES" data-testid="widget-custom-properties">
            <AssetCustomPropertiesPanel
              :widget-settings="getCustomPropertiesWidgetSettings(widget?.config)"
              :defs="customProperties"
              :values="product?.extension || {}"
              :error="customPropsError"
              entity-type="dataProduct"
              :can-view="customPropsCanView"
              :can-edit="canEditCustomProperties"
              :on-property-save="onCustomPropertySave"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.KNOWLEDGE_ARTICLE && product" data-testid="widget-knowledge-pages">
            <WidgetKnowledgePagesCell :entity-id="product.id" entity-type="dataProduct" />
          </div>
        </template>
      </GenericTab>
      <template v-else>
      <div style="margin-bottom: 12px">
        <Button
          data-testid="edit-data-product-custom-properties"
          :disabled="!product || !canEditCustomFields || !customProperties.length"
          @click="propsOpen = true"
        >
          {{ t('asset.editCustomProperties') }}
        </Button>
      </div>
      <AssetCustomPropertiesPanel
        :defs="customProperties"
        :values="product?.extension || {}"
        :error="customPropsError"
        entity-type="dataProduct"
      :can-view="customPropsCanView"
      :can-edit="canEditCustomProperties"
      :on-property-save="onCustomPropertySave"
      />
      </template>
    </template>

    <template #contract>
      <AssetContractTab
        v-if="product && activeTab === DataProductTabs.CONTRACT"
        :entity-id="product.id"
        entity-type="dataProduct"
        :entity-name="product.displayName || product.name"
        :entity-fqn="product.fullyQualifiedName"
        :tab-active="activeTab === DataProductTabs.CONTRACT"
      />
    </template>
    <template #data_observability>
      <GenericTab v-if="widgetLayoutFor('data_observability') !== null" :layout="widgetLayoutFor('data_observability') ?? []" page-type="DataProduct">
        <template #widget="{ contentKey }">
          <div v-if="contentKey === DetailWidgetKeys.DESCRIPTION && product" data-testid="widget-description">
            <EntityDescriptionCell
              :description="product.description"
              :entity-name="product.displayName || product.name"
              :has-edit-access="canEditDescription"
              :expanded="true"
              :remove-blur="true"
              :on-description-update="onDescriptionUpdate"
            />
          </div>
        </template>
      </GenericTab>
      <DataQualityDashboard
        v-if="product"
        is-governance-view
        class-name="data-quality-governance-tab-wrapper"
        :hidden-filters="['dataProducts']"
        :initial-filters="productDqInitialFilters"
      />
    </template>

  </EntityDetailShell>
  <AddAssetsModal
    :open="addAssetsOpen"
    :owner-name="product?.displayName || product?.name || ''"
    :existing-fqns="assets.map((a) => a.fullyQualifiedName || a.name)"
    @confirm="onConfirmAddAssets"
    @cancel="addAssetsOpen = false"
  />
  <CustomPropertiesEditModal
    :open="propsOpen"
    :defs="customProperties"
    :values="product?.extension || {}"
    :saving="propsSaving"
    @save="onSaveCustomProperties"
    @cancel="propsOpen = false"
  />
  <FormModal
    :open="editOpen"
    :title="t('governance.dataProducts.editTitle')"
    :ok-text="t('crud.edit')"
    :cancel-text="t('crud.cancel')"
    :confirm-loading="saving"
    @ok="onSave" @cancel="editOpen = false">
    <Form layout="vertical">
      <Form.Item :label="t('crud.displayName')" :extra="t('crud.displayNameHelp')">
        <Input v-model:value="editForm.displayName" />
      </Form.Item>
      <Form.Item :label="t('crud.description')" required>
        <SmRichTextEditor
              :key="editKey"
              ref="descriptionEditorRef"
              :autofocus="true"
              :initial-value="editForm.description"
            />
      </Form.Item>
      <Form.Item :label="t('governance.dataProducts.domains')" required>
        <Select v-model:value="editForm.domainFqns" mode="multiple">
          <Select.Option
            v-for="domain in domains"
            :key="domain.id"
            :value="domain.fullyQualifiedName || domain.name"
          >
            {{ entityLabel(domain) }}
          </Select.Option>
        </Select>
      </Form.Item>
    </Form>
  </FormModal>

  <FormModal
    :open="styleOpen"
    :title="t('label.style')"
    :ok-text="t('crud.save')"
    :cancel-text="t('crud.cancel')"
    @ok="onSaveStyle"
    @cancel="styleOpen = false"
  >
    <Form layout="vertical">
      <Form.Item :label="t('label.icon')">
        <Input v-model:value="styleForm.iconURL" data-testid="data-product-style-icon" />
      </Form.Item>
      <Form.Item :label="t('label.color')">
        <Input v-model:value="styleForm.color" data-testid="data-product-style-color" />
      </Form.Item>
    </Form>
  </FormModal>
  <FormModal
    :open="odpsOpen"
    :title="t('governance.dataProducts.odpsImport')"
    :ok-text="t('crud.create')"
    :cancel-text="t('crud.cancel')"
    :confirm-loading="odpsSaving"
    @ok="onSubmitOdps"
    @cancel="odpsOpen = false"
  >
    <Form layout="vertical">
      <p v-if="odpsMessage" data-testid="odps-import-error">{{ odpsMessage }}</p>
      <Form.Item :label="t('governance.dataProducts.odpsYaml')">
        <Input.TextArea v-model:value="odpsYaml" :rows="12" data-testid="odps-yaml-input" />
      </Form.Item>
    </Form>
  </FormModal>

</template>

<style scoped>
.entity-detail__tab-lead {
  color: var(--sm-text-secondary);
  margin-top: 12px;
}
</style>
