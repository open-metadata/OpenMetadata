<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
import { computed, h, onMounted, reactive, ref, watch } from 'vue';
import { useI18n } from 'vue-i18n';
import { useRouter } from 'vue-router';
import { useAuthStore } from '@/stores/auth';
import {Alert, Button, Form, Input, Segmented, Select, message} from 'ant-design-vue';
import { AppstoreOutlined, TableOutlined } from '@ant-design/icons-vue';
import SmTable from '@/components/shared/SmTable.vue';
import SmRichTextEditor from '@/components/shared/SmRichTextEditor.vue';
import EntityDescriptionCell from '@/components/shared/EntityDescriptionCell.vue';
import WidgetCertificationCell from '@/components/shared/widgets/WidgetCertificationCell.vue';
import WidgetExpertsCell from '@/components/shared/widgets/WidgetExpertsCell.vue';
import WidgetOwnersCell from '@/components/shared/widgets/WidgetOwnersCell.vue';
import WidgetTagsCell from '@/components/shared/widgets/WidgetTagsCell.vue';
import WidgetTierCell from '@/components/shared/widgets/WidgetTierCell.vue';
import FormModal from '@/components/shared/FormModal.vue';
import { DetailWidgetKeys } from '@/catalog/detailWidgetDispatch';
import { isDetailWired } from '@/catalog/entityRoutes';
import GenericTab from '@/components/customize/GenericTab.vue';
import { resolveWidgetLayout } from '@/composables/customizeWidgetLayout';
import { usePersonaViewMode } from '@/composables/usePersonaViewMode';
import EntityCardGrid, { type EntityCardItem } from '@/features/crud/EntityCardGrid.vue';
import { getCustomPropertiesWidgetSettings } from '@/views/admin/persona/editors/customPropertiesWidgetSettings';
import { findCustomizedTabEntry, getDetailsTabWithNewLabel, useCustomPages } from '@/composables/useCustomPages';
import { isUnconditionalMountTab, isWidgetLayoutTab } from '@/views/admin/persona/editors/customizePageData';
import type { WidgetConfig } from '@/views/admin/persona/editors/customizeTypes';
import { listEntityActivity } from '@/api/activity';
import { getDomainDryRunImpacts, type BulkAssetResponse, type BulkAssetResult } from '@/api/bulkAssets';
import { latestGovernanceVersionPath } from '@/api/governanceVersions';
import { getDomainVersionPath } from '@/catalog/versionPaths';
import { listConversations } from '@/api/conversations';
import { listCustomProperties } from '@/api/customProperties';
import {
  addDomainAssets,
  addDomainFollower,
  deleteDomain,
  getDomainByName,
  listDomainAssets,
  patchDomain,
  removeDomainAssets,
  removeDomainFollower,
  updateDomain,
  updateDomainVotes,
} from '@/api/domains';
import { searchDataProducts } from '@/api/dataProducts';
import { getVoteStatus, type VoteType } from '@/api/votes';
import { useOfficialMarketplaceTab } from '@/composables/useOfficialMarketplaceTab';
import { DomainTabs } from '@/catalog/marketplaceTabs';
import MarketplaceFollowVote from '@/components/marketplace/MarketplaceFollowVote.vue';
import GovernanceManageMenu, { type GovernanceManageMenuItem } from '@/components/governance/GovernanceManageMenu.vue';
import DataQualityDashboard from '@/features/quality/DataQualityDashboard.vue';
import type { DataProduct } from '@/types/governance';
import type { OperationPermissions } from '@/api/permissions';
import { getDerivedPermissionFlags } from '@/api/permissions';
import { usePermissionStore } from '@/stores/permissions';
import { confirmDelete } from '@/features/crud/confirmDelete';
import AddAssetsModal from '@/features/crud/AddAssetsModal.vue';
import ActivityFeedTab from '@/features/activity/ActivityFeedTab.vue';
import AssetCustomPropertiesPanel from '@/features/crud/AssetCustomPropertiesPanel.vue';
import BulkAssetResultPanel from '@/features/crud/BulkAssetResultPanel.vue';
import CustomPropertiesEditModal from '@/features/crud/CustomPropertiesEditModal.vue';
import EntityDetailShell from '@/features/crud/EntityDetailShell.vue';
import { entityLabel } from '@/features/crud/paging';
import WidgetDomainTypeCell from '@/components/shared/widgets/WidgetDomainTypeCell.vue';
import { toEntityLink } from '@/quality/entityLink';
import {
  certificationPatch,
  domainTypePatch,
  entityRefsPatch,
  extensionPatch,
  ownersPatch,
  tagsPatch,
  type TagLabelInput,
} from '@/governance/assetPatch';
import { loadGovernanceCatalog, type GovernanceCatalog } from '@/governance/catalogOptions';
import type { EntityBreadcrumb, EntityDetailTab, EntityListColumn } from '@/features/crud/types';
import type { ActivityEvent, Conversation, CustomPropertyDef } from '@/types/collaboration';
import { DOMAIN_TYPES, type Domain } from '@/types/governance';
import type { EntityRef } from '@/types/api';
import type { PageViewMode } from '@/types/persona';

const props = defineProps<{ fqn: string; tab?: string; subTab?: string }>();
const { t } = useI18n();
const router = useRouter();
const auth = useAuthStore();
const permissionStore = usePermissionStore();
const loading = ref(false);
const errorMessage = ref('');
const domain = ref<Domain | null>(null);
const assets = ref<EntityRef[]>([]);
const { activeTab } = useOfficialMarketplaceTab('domain');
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
const dryRunImpacts = ref<BulkAssetResponse[]>([]);
const pendingAssets = ref<EntityRef[]>([]);
const dryRunSaving = ref(false);
const removingFqn = ref<string | null>(null);
const editForm = reactive({
  displayName: '',
  description: '',
  domainType: 'Source-aligned',
});

const breadcrumbs = computed<EntityBreadcrumb[]>(() => [
  { label: t('nav.marketplace'), to: { name: 'marketplace-overview' } },
  { label: t('governance.domains.title'), to: { name: 'governance-domains' } },
  { label: entityLabel(domain.value) || t('governance.domains.title') },
]);

// C-4 consume side: the selected persona's Domain page replaces these
// tabs (official `getDetailsTabWithNewLabel` — see `useCustomPages.ts`).
// No tab is preserved: every rendered key resolves to an official
// Domain id, exactly (`assets`) or through an alias (`documentation` →
// `overview`, `subdomains` → `subDomains`, `activity_feed` → `activity`,
// `custom_properties` → `customProperties`), so a customization can
// remove any of them.
const { customizedPage } = useCustomPages('Domain');

const tabs = computed<EntityDetailTab[]>(() =>
  getDetailsTabWithNewLabel(
    [
      { key: DomainTabs.DOCUMENTATION, label: t('asset.tabs.documentation'), testId: 'domain-tab-documentation' },
      { key: DomainTabs.SUBDOMAINS, label: t('governance.domains.subDomainsTab'), testId: 'domain-tab-subdomains' },
      { key: DomainTabs.DATA_PRODUCTS, label: t('nav.dataProducts'), testId: 'domain-tab-data-products' },
      { key: DomainTabs.ACTIVITY_FEED, label: t('governance.domains.activityTab'), testId: 'domain-tab-activity' },
      { key: DomainTabs.ASSETS, label: t('governance.domains.assetsTab'), testId: 'domain-tab-assets' },
      { key: DomainTabs.CUSTOM_PROPERTIES, label: t('governance.domains.customPropertiesTab'), testId: 'domain-tab-custom-properties' },
      { key: DomainTabs.DATA_OBSERVABILITY, label: t('asset.tabs.dataObservability'), testId: 'domain-tab-data-observability' },
    ],
    customizedPage.value?.tabs,
  ),
);

// Widget layer (B-8, batch 6 mount-gate convergence): the widget grid
// mounts on this page type's widget-layout tab (Domain:
// documentation, rendered by the `overview` slot) — with the default
// layout when no customized page exists (the official
// getLayoutFromCustomizedPage default branch), because the
// documentation tab is an unconditional-mount tab
// (`isUnconditionalMountTab`, verified against pin: the documentation
// default layout's widgets are all dispatched by this view's chains
// and the default panel's rows map 1:1 onto grid widgets; the
// name/fqn rows are shell chrome and the read-only parent row has no
// pin page equivalent). When a customized page exists, the grid
// renders the entry's resolved layout. The unconditional branch fires
// only for the mount slot key (`overview`): the same function also
// gates the assets, subDomains, activity and customProperties slots,
// which keep their fixed panels. The editor saves ALL tabs with
// layout: [] on the non-mount ones, so entry resolution alone would
// blank every other tab; non-mount tabs always keep their existing
// panels. The entry's own id — never the rendered key — is passed to
// the layout resolver, because the official lookup matches tab
// entries by id only (`customizeWidgetLayout.ts`).
// Dispatch-resolvable keys with no branch in this view's widget chains,
// absent on purpose, so their cells stay empty (same disclosure format
// as AssetDetailView): DATA_PRODUCTS / DOMAIN / REVIEWER — the Domain
// spec (`entity/domains/domain.json`) carries no such fields, so there
// is no supporting data; KNOWLEDGE_ARTICLE — no knowledge-article data
// source exists in the product. LEFT_PANEL is structural, not a missing
// branch: GenericTab renders the panel's children and never offers the
// panel itself to the slot.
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
  if (!entry && (tabKey !== 'documentation' || !isUnconditionalMountTab('Domain', tabId))) {
    return null;
  }
  if (entry && (!entry.id || !isWidgetLayoutTab('Domain', entry.id))) {
    return null;
  }
  return resolveWidgetLayout('Domain', tabId, customizedPage.value);
}

/**
 * D-4 derived flags (official getDerivedPermissionFlags, DescriptionWidget
 * shape): the entity's `deleted` gates every Edit* flag. Domain carries
 * `deleted` in the spec (pin generated domain.ts), so it is passed like
 * every other entity.
 */
const domainFlags = computed(() =>
  getDerivedPermissionFlags(ops.value ?? {}, domain.value?.deleted === true),
);

/**
 * P1 both lines for asset writes: the server authorizes EDIT_ALL on the
 * domain for assets/add|remove, and isAdminUser ORs in on top. A failed or
 * missing permission fetch denies (fail-closed). Field-level EditAll is
 * read through the derivation now, not raw.
 */
const canEditAssets = computed(
  () => permissionStore.isAdminUser || domainFlags.value.canEditAll,
);
const canEditDescription = computed(() => domainFlags.value.canEditDescription);
const canEditCustomFields = computed(() => domainFlags.value.canEditCustomFields);
/**
 * D-4 header gates (pin DataAssetsHeader): the edit modal writes
 * displayName/description/domainType, so it is the OR of those field
 * flags; delete is the soft-delete action, so it additionally requires
 * !deleted. The P1 admin line ORs in on top of both.
 */
const canEditDomain = computed(
  () =>
    permissionStore.isAdminUser ||
    domainFlags.value.canEditDescription ||
    domainFlags.value.canEditDisplayName,
);
const canDeleteDomain = computed(
  () =>
    domain.value?.deleted !== true &&
    (permissionStore.isAdminUser || domainFlags.value.canDelete),
);
/**
 * D-2 batch 5a DomainType gate (pin `canEditAll`, `EditAll`): P1 both
 * lines, `isAdminUser || canEditAll`. The `domainFlags` derivation
 * already passes the domain's `deleted` flag (A8 frozen rule).
 */
const canEditDomainType = computed(
  () => permissionStore.isAdminUser || domainFlags.value.canEditAll,
);
/** Custom-properties read gate: null while the permission fetch is still resolving. */
const customPropsCanView = computed<boolean | null>(() =>
  loading.value ? null : ops.value ? domainFlags.value.canViewCustomFields : false,
);

/**
 * D-2 batch 2 widget-cell gates (P1 dual line): each action gate ORs
 * `isAdminUser` with the derived flag — never only one. `can('…')`
 * covers operations with no named `canEdit*` flag (EditCertification).
 */
const catalog = ref<GovernanceCatalog>({ owners: [], tags: [], domains: [] });
const canEditTags = computed(() => permissionStore.isAdminUser || domainFlags.value.canEditTags);
const canEditGlossaryTerms = computed(
  () => permissionStore.isAdminUser || domainFlags.value.canEditGlossaryTerms,
);
const canEditOwners = computed(() => permissionStore.isAdminUser || domainFlags.value.canEditOwners);
const canEditTier = computed(() => permissionStore.isAdminUser || domainFlags.value.canEditTier);
const canEditCertification = computed(
  () => permissionStore.isAdminUser || domainFlags.value.can('EditCertification'),
);
const canEditCustomProperties = computed(
  () => permissionStore.isAdminUser || domainFlags.value.canEditCustomFields,
);

const assetColumns = computed<EntityListColumn[]>(() => [
  { title: t('crud.name'), dataIndex: 'name', key: 'name' },
  { title: t('crud.type'), dataIndex: 'type', key: 'type', width: 140 },
  { title: t('crud.fqn'), dataIndex: 'fullyQualifiedName', key: 'fullyQualifiedName' },
  { title: '', key: 'actions', width: 110 },
]);

const subDomainColumns = computed<EntityListColumn[]>(() => [
  { title: t('crud.name'), dataIndex: 'name', key: 'name' },
  { title: t('crud.type'), dataIndex: 'type', key: 'type', width: 140 },
  { title: t('crud.fqn'), dataIndex: 'fullyQualifiedName', key: 'fullyQualifiedName' },
]);

// B-10: the sub-domains list gets the same table/card toggle as the
// list pages (pin `SubDomainsTable.component` + `usePersonaViewMode`).
// Sub-domains are the domain's own children — already loaded with
// the detail, no paging to reset on a view change. The toggle lives
// on the default (non-customized) rendering only; a customized
// subDomains tab renders its widget grid instead.
const subDomainPersonaView = usePersonaViewMode('subDomains');
const selectedSubDomainView = ref<PageViewMode | null>(null);
const subDomainView = computed<PageViewMode>(
  () => selectedSubDomainView.value ?? subDomainPersonaView.value,
);
const subDomainViewOptions = [
  { value: 'table', label: () => h(TableOutlined) },
  { value: 'card', label: () => h(AppstoreOutlined) },
];
const subDomainCardItems = computed<EntityCardItem[]>(() =>
  (domain.value?.children ?? []).map((child) => ({
    id: child.id ?? child.fullyQualifiedName ?? child.name,
    title: entityLabel(child),
    meta: child.type,
    testId: child.id ?? child.name,
  })),
);

async function load(): Promise<void> {
  loading.value = true;
  errorMessage.value = '';
  try {
    domain.value = await getDomainByName(props.fqn);
    const fqn = domain.value.fullyQualifiedName || domain.value.name;
    ops.value = fqn
      ? await permissionStore.getEntityPermissionByFqn('domain', fqn).catch(() => null)
      : null;
    try {
      assets.value = (await listDomainAssets(domain.value.id, 50)).data;
    } catch {
      assets.value = [];
    }
    try {
      const [activityPage, conversationPage] = await Promise.all([
        listEntityActivity('domain', fqn),
        listConversations({ entityLink: toEntityLink('domain', fqn), limit: 20 }),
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
      customProperties.value = await listCustomProperties('domain');
      customPropsError.value = '';
    } catch (error) {
      customProperties.value = [];
      customPropsError.value = error instanceof Error ? error.message : t('crud.loadFailed');
    }
  } catch (error) {
    domain.value = null;
    assets.value = [];
    ops.value = null;
    errorMessage.value = error instanceof Error ? error.message : t('crud.loadFailed');
  } finally {
    loading.value = false;
  }
}

/**
 * Official useAssetSelectionState.handleSave (domain branch): a domain
 * add first runs with {dryRun: true}; when the dryRun answer carries
 * hasSideEffects rows, the save stops and the impacts + pending entities
 * wait for the user's confirm (confirmDomainAssetMove) or cancel.
 * Product entry differs — official dryRuns inside the asset-selection
 * modal's save, the product dryRuns on the AddAssetsModal confirm —
 * but the step, the pending set and the confirm/cancel pair are the
 * official ones; the picker closes and the impact panel renders in the
 * assets tab so the pending selection stays visible while deciding.
 */
async function onConfirmAddAssets(selected: EntityRef[]): Promise<void> {
  if (!domain.value) {
    return;
  }
  const fqn = domain.value.fullyQualifiedName || domain.value.name;
  try {
    const dryRun = await addDomainAssets(fqn, selected, { dryRun: true });
    const impacts = getDomainDryRunImpacts(dryRun);
    if (impacts.length > 0) {
      dryRunImpacts.value = impacts;
      pendingAssets.value = selected;
      addAssetsOpen.value = false;
      return;
    }
    await submitDomainAssets(fqn, selected);
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('crud.updateFailed'));
  }
}

async function submitDomainAssets(fqn: string, selected: EntityRef[]): Promise<void> {
  bulkResult.value = await addDomainAssets(fqn, selected);
  addAssetsOpen.value = false;
  message.success(t('governance.domains.assetsUpdated'));
  await load();
}

async function onConfirmDryRun(): Promise<void> {
  if (!domain.value || !pendingAssets.value.length) {
    return;
  }
  const fqn = domain.value.fullyQualifiedName || domain.value.name;
  dryRunSaving.value = true;
  try {
    await submitDomainAssets(fqn, pendingAssets.value);
    dryRunImpacts.value = [];
    pendingAssets.value = [];
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('crud.updateFailed'));
  } finally {
    dryRunSaving.value = false;
  }
}

function onCancelDryRun(): void {
  dryRunImpacts.value = [];
  pendingAssets.value = [];
}

async function onRemoveAsset(asset: EntityRef): Promise<void> {
  if (!domain.value) {
    return;
  }
  const confirmed = await confirmDelete({
    title: t('crud.deleteTitle'),
    content: t('governance.domains.removeAssetConfirm', {
      name: asset.displayName || asset.name,
    }),
    okText: t('crud.delete'),
    cancelText: t('crud.cancel'),
  });
  if (!confirmed) {
    return;
  }
  const fqn = domain.value.fullyQualifiedName || domain.value.name;
  removingFqn.value = asset.fullyQualifiedName || asset.name;
  try {
    bulkResult.value = await removeDomainAssets(fqn, [asset]);
    message.success(t('governance.domains.assetsUpdated'));
    await load();
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('crud.updateFailed'));
  } finally {
    removingFqn.value = null;
  }
}

async function onSaveCustomProperties(next: Record<string, unknown>): Promise<void> {
  if (!domain.value) {
    return;
  }
  propsSaving.value = true;
  try {
    await patchDomain(domain.value.id, extensionPatch(domain.value.extension, next));
    propsOpen.value = false;
    message.success(t('asset.propsUpdated'));
    await load();
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('asset.updateFailed'));
  } finally {
    propsSaving.value = false;
  }
}

async function onDeleteDomain(): Promise<void> {
  if (!domain.value) {
    return;
  }
  const confirmed = await confirmDelete({
    title: t('crud.deleteTitle'),
    content: t('crud.deleteConfirm', { name: domain.value.displayName || domain.value.name }),
    okText: t('crud.delete'),
    cancelText: t('crud.cancel'),
  });
  if (!confirmed) {
    return;
  }
  try {
    await deleteDomain(domain.value.id, { hardDelete: true, recursive: true });
    message.success(t('crud.deletedName', { name: domain.value.displayName || domain.value.name }));
    await router.push({ name: 'governance-domains' });
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('crud.deleteFailed'));
  }
}

function openEdit(): void {
  if (!domain.value) {
    return;
  }
  editForm.displayName = domain.value.displayName || '';
  editForm.description = domain.value.description || '';
  editForm.domainType = domain.value.domainType;
  // Rebuild the rich-text editor so it opens on the current description.
  editKey.value += 1;
  editOpen.value = true;
}

async function onSave(): Promise<void> {
  if (!domain.value) {
    return;
  }
  saving.value = true;
  try {
    await updateDomain({
      name: domain.value.name,
      description: descriptionEditorRef.value?.getEditorContent()?.trim() ?? editForm.description.trim(),
      domainType: editForm.domainType,
      displayName: editForm.displayName.trim() || undefined,
      parent: domain.value.parent?.fullyQualifiedName || domain.value.parent?.name,
    });
    editOpen.value = false;
    message.success(t('governance.domains.updated'));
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
  if (!domain.value) {
    return;
  }
  await updateDomain({
    name: domain.value.name,
    description,
    domainType: domain.value.domainType,
    displayName: domain.value.displayName || undefined,
    parent: domain.value.parent?.fullyQualifiedName || domain.value.parent?.name,
  });
  message.success(t('governance.domains.updated'));
  await load();
}

/**
 * D-2 batch 2 widget-cell saves: each is one field's JSON Patch
 * (governance saves go through PATCH, not the full PUT — the
 * CreateDomainRequest body does not carry these fields, so a PUT
 * would drop them). Each throws on failure so the cell keeps its
 * editor open.
 */
async function onTagsChange(tags: TagLabelInput[]): Promise<void> {
  if (!domain.value) {
    return;
  }
  await patchDomain(domain.value.id, tagsPatch(domain.value.tags, tags));
  message.success(t('governance.domains.updated'));
  await load();
}

/**
 * D-2 batch 5a DomainType cell save: one JSON Patch op on the type
 * (pin `onUpdate({...domain, domainType})` shape). Throws on failure
 * so the cell keeps its editor open.
 */
async function onDomainTypeUpdate(domainType: string): Promise<void> {
  if (!domain.value) {
    return;
  }
  await patchDomain(domain.value.id, domainTypePatch(domain.value.domainType, domainType));
  message.success(t('governance.domains.updated'));
  await load();
}

async function onOwnersChange(owners: Array<{ id: string; type: 'user' | 'team' }>): Promise<void> {
  if (!domain.value) {
    return;
  }
  await patchDomain(domain.value.id, ownersPatch(domain.value.owners, owners));
  message.success(t('governance.domains.updated'));
  await load();
}

async function onExpertsChange(experts: Array<{ id: string; type: 'user' | 'team' }>): Promise<void> {
  if (!domain.value) {
    return;
  }
  await patchDomain(domain.value.id, entityRefsPatch('/experts', domain.value.experts, experts));
  message.success(t('governance.domains.updated'));
  await load();
}

async function onCertificationChange(tagFqn?: string): Promise<void> {
  if (!domain.value) {
    return;
  }
  await patchDomain(domain.value.id, certificationPatch(domain.value.certification, tagFqn));
  message.success(t('governance.domains.updated'));
  await load();
}

async function onCustomPropertySave(name: string, value: unknown): Promise<void> {
  if (!domain.value) {
    return;
  }
  const next = { ...(domain.value.extension ?? {}) };
  if (value === undefined) {
    delete next[name];
  } else {
    next[name] = value;
  }
  await patchDomain(domain.value.id, extensionPatch(domain.value.extension, next));
  message.success(t('asset.propsUpdated'));
  await load();
}

async function onOpenVersions(): Promise<void> {
  // B-9 #2: the version route still addresses the domain by id, so the
  // version entry needs the loaded entity's id; with no domain loaded
  // there is nothing to open (the button is disabled then).
  const targetId = domain.value?.id;
  if (!targetId) {
    return;
  }
  try {
    const path = await latestGovernanceVersionPath('domain', targetId, (version) => getDomainVersionPath(targetId, version));
    if (!path) {
      message.info(t('asset.versionsEmpty'));
      return;
    }
    await router.push(path);
  } catch {
    message.error(t('asset.versionsFailed'));
  }
}

function openSubDomain(subDomain: EntityRef): void {
  // B-9 #2: sub-domain links carry the fully qualified name now (the
  // EntityRef already carries it). An empty FQN links nowhere: never
  // fall back to `name` — a bare name is not an addressable FQN.
  const fqn = subDomain.fullyQualifiedName;
  if (!fqn) {
    return;
  }
  void router.push({ name: 'governance-domain', params: { fqn } });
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
const followers = computed(() => domain.value?.followers ?? []);
const isFollowing = computed(
  () => Boolean(currentUserId.value) && followers.value.some((follower) => follower.id === currentUserId.value),
);
const voteStatus = computed(() => getVoteStatus(currentUserId.value, domain.value?.votes));
const followLoading = ref(false);
const voteLoading = ref(false);

async function onToggleFollow(): Promise<void> {
  if (!domain.value?.id || !currentUserId.value) {
    return;
  }
  followLoading.value = true;
  try {
    if (isFollowing.value) {
      await removeDomainFollower(domain.value.id, currentUserId.value);
    } else {
      await addDomainFollower(domain.value.id, currentUserId.value);
    }
    await load();
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('asset.followFailed'));
  } finally {
    followLoading.value = false;
  }
}

async function onToggleVote(direction: 'votedUp' | 'votedDown'): Promise<void> {
  if (!domain.value?.id || !currentUserId.value) {
    return;
  }
  voteLoading.value = true;
  try {
    const next: VoteType = voteStatus.value === direction ? 'unVoted' : direction;
    await updateDomainVotes(domain.value.id, next);
    await load();
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('asset.voteFailed'));
  } finally {
    voteLoading.value = false;
  }
}

const styleOpen = ref(false);
const styleForm = reactive({ iconURL: '', color: '' });

function openStyle(): void {
  styleForm.iconURL = domain.value?.style?.iconURL || '';
  styleForm.color = domain.value?.style?.color || '';
  styleOpen.value = true;
}

async function onSaveStyle(): Promise<void> {
  if (!domain.value) {
    return;
  }
  try {
    await updateDomain({
      name: domain.value.name,
      description: domain.value.description || '',
      domainType: domain.value.domainType,
      displayName: domain.value.displayName,
      style: {
        iconURL: styleForm.iconURL.trim() || undefined,
        color: styleForm.color.trim() || undefined,
        coverImage: domain.value.style?.coverImage,
        coverImagePosition: domain.value.style?.coverImagePosition,
      },
    });
    styleOpen.value = false;
    await load();
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('server.unexpected-error'));
  }
}

const manageItems = computed<GovernanceManageMenuItem[]>(() => {
  const items: GovernanceManageMenuItem[] = [];
  if (canEditDomain.value) {
    items.push({
      key: 'rename',
      id: 'edit-domain',
      name: t('label.rename'),
      onClick: () => openEdit(),
    });
    items.push({
      key: 'style',
      id: 'style-domain',
      name: t('label.style'),
      onClick: () => openStyle(),
    });
  }
  if (canDeleteDomain.value) {
    items.push({
      key: 'delete',
      id: 'delete-domain',
      name: t('crud.delete'),
      danger: true,
      onClick: () => { void onDeleteDomain(); },
    });
  }
  return items;
});

const domainProducts = ref<DataProduct[]>([]);
const domainProductsLoading = ref(false);

async function loadDomainProducts(): Promise<void> {
  const fqn = domain.value?.fullyQualifiedName;
  if (!fqn) {
    domainProducts.value = [];
    return;
  }
  domainProductsLoading.value = true;
  try {
    const page = await searchDataProducts(`domains.fullyQualifiedName:\"${fqn}\"`, 0, 25);
    domainProducts.value = page.data;
  } catch {
    domainProducts.value = [];
  } finally {
    domainProductsLoading.value = false;
  }
}

const domainDqInitialFilters = computed(() =>
  domain.value?.fullyQualifiedName ? { domainFqn: domain.value.fullyQualifiedName } : undefined,
);


watch(
  () => props.fqn,
  () => {
    void load();
  },
);

watch(
  () => [activeTab.value, domain.value?.fullyQualifiedName] as const,
  ([tab]) => {
    if (tab === DomainTabs.DATA_PRODUCTS) {
      void loadDomainProducts();
    }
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
    :title="entityLabel(domain) || t('governance.domains.title')"
    :name="domain?.name"
    :fqn="domain?.fullyQualifiedName"
    :lead="t('governance.domains.lead')"
    :loading="loading"
    :error="errorMessage"
    :empty="!domain && !loading && !errorMessage"
    :breadcrumbs="breadcrumbs"
    :tabs="domain ? tabs : []"
    v-model:active-tab="activeTab"
  >
    <template #actions>
      <MarketplaceFollowVote
        v-if="domain"
        :is-following="isFollowing"
        :follow-loading="followLoading"
        :follow-disabled="!domain?.id || !currentUserId"
        :vote-status="voteStatus"
        :vote-loading="voteLoading"
        :vote-disabled="!domain?.id || !currentUserId"
        :up-votes="domain.votes?.upVotes ?? 0"
        :down-votes="domain.votes?.downVotes ?? 0"
        @toggle-follow="onToggleFollow"
        @toggle-vote="onToggleVote"
      />
      <Button data-testid="domain-versions" :disabled="!domain" @click="onOpenVersions">{{ t('governance.versions.openVersions') }}</Button>
      <GovernanceManageMenu :items="manageItems" :entity-label="t('label.domain')" />
    </template>
    <template #documentation>
      <GenericTab v-if="widgetLayoutFor('documentation') !== null" :layout="widgetLayoutFor('documentation') ?? []" page-type="Domain">
        <template #widget="{ contentKey, widget }">
          <div v-if="contentKey === DetailWidgetKeys.DESCRIPTION && domain" data-testid="widget-description">
            <EntityDescriptionCell
              :description="domain.description"
              :entity-name="domain.displayName || domain.name"
              :has-edit-access="canEditDescription"
              :expanded="true"
              :remove-blur="true"
              :on-description-update="onDescriptionUpdate"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.OWNERS && domain" data-testid="widget-owners">
            <WidgetOwnersCell
              :owners="domain.owners"
              :options="catalog.owners"
              :has-edit-access="canEditOwners"
              :on-change="onOwnersChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.EXPERTS && domain" data-testid="widget-experts">
            <WidgetExpertsCell
              :experts="domain.experts"
              :options="catalog.owners"
              :has-edit-access="canEditOwners"
              :on-change="onExpertsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.DOMAIN_TYPE && domain" data-testid="widget-domain-type">
            <WidgetDomainTypeCell
              :domain-type="domain.domainType"
              :has-edit-access="canEditDomainType"
              :on-save="onDomainTypeUpdate"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.TAGS && domain" data-testid="widget-tags">
            <WidgetTagsCell
              tag-type="Classification"
              :tags="domain.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditTags"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.GLOSSARY_TERMS && domain" data-testid="widget-glossary-terms">
            <WidgetTagsCell
              tag-type="Glossary"
              :tags="domain.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditGlossaryTerms"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.TIER && domain" data-testid="widget-tier">
            <WidgetTierCell
              :tags="domain.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditTier"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.CERTIFICATION && domain" data-testid="widget-certification">
            <WidgetCertificationCell
              :certification-tag-fqn="domain.certification?.tagLabel?.tagFQN"
              :options="catalog.tags"
              :has-edit-access="canEditCertification"
              :on-change="onCertificationChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.CUSTOM_PROPERTIES" data-testid="widget-custom-properties">
            <AssetCustomPropertiesPanel
              :widget-settings="getCustomPropertiesWidgetSettings(widget?.config)"
              :defs="customProperties"
              :values="domain?.extension || {}"
              :error="customPropsError"
              entity-type="domain"
              :can-view="customPropsCanView"
              :can-edit="canEditCustomProperties"
              :on-property-save="onCustomPropertySave"
            />
          </div>
        </template>
      </GenericTab>
      <!-- D-1 CustomProperties (official DOCUMENTATION y=7): the same
           read panel as the independent custom-properties tab, without
           its edit button — inline editing stays in the tab (D-2 batch 2). -->
      <AssetCustomPropertiesPanel
        :defs="customProperties"
        :values="domain?.extension || {}"
        :error="customPropsError"
        entity-type="domain"
        :can-view="customPropsCanView"
      />
    </template>
    <template #assets>
      <GenericTab v-if="widgetLayoutFor('assets') !== null" :layout="widgetLayoutFor('assets') ?? []" page-type="Domain">
        <template #widget="{ contentKey, widget }">
          <div v-if="contentKey === DetailWidgetKeys.DESCRIPTION && domain" data-testid="widget-description">
            <EntityDescriptionCell
              :description="domain.description"
              :entity-name="domain.displayName || domain.name"
              :has-edit-access="canEditDescription"
              :expanded="true"
              :remove-blur="true"
              :on-description-update="onDescriptionUpdate"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.OWNERS && domain" data-testid="widget-owners">
            <WidgetOwnersCell
              :owners="domain.owners"
              :options="catalog.owners"
              :has-edit-access="canEditOwners"
              :on-change="onOwnersChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.EXPERTS && domain" data-testid="widget-experts">
            <WidgetExpertsCell
              :experts="domain.experts"
              :options="catalog.owners"
              :has-edit-access="canEditOwners"
              :on-change="onExpertsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.DOMAIN_TYPE && domain" data-testid="widget-domain-type">
            <WidgetDomainTypeCell
              :domain-type="domain.domainType"
              :has-edit-access="canEditDomainType"
              :on-save="onDomainTypeUpdate"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.TAGS && domain" data-testid="widget-tags">
            <WidgetTagsCell
              tag-type="Classification"
              :tags="domain.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditTags"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.GLOSSARY_TERMS && domain" data-testid="widget-glossary-terms">
            <WidgetTagsCell
              tag-type="Glossary"
              :tags="domain.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditGlossaryTerms"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.TIER && domain" data-testid="widget-tier">
            <WidgetTierCell
              :tags="domain.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditTier"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.CERTIFICATION && domain" data-testid="widget-certification">
            <WidgetCertificationCell
              :certification-tag-fqn="domain.certification?.tagLabel?.tagFQN"
              :options="catalog.tags"
              :has-edit-access="canEditCertification"
              :on-change="onCertificationChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.CUSTOM_PROPERTIES" data-testid="widget-custom-properties">
            <AssetCustomPropertiesPanel
              :widget-settings="getCustomPropertiesWidgetSettings(widget?.config)"
              :defs="customProperties"
              :values="domain?.extension || {}"
              :error="customPropsError"
              entity-type="domain"
              :can-view="customPropsCanView"
              :can-edit="canEditCustomProperties"
              :on-property-save="onCustomPropertySave"
            />
          </div>
        </template>
      </GenericTab>
      <template v-else>
      <div style="margin-bottom: 12px">
        <Button
          type="primary"
          data-testid="add-domain-assets"
          :disabled="!domain || !canEditAssets"
          @click="addAssetsOpen = true"
        >
          {{ t('governance.domains.addAssets') }}
        </Button>
      </div>
      <BulkAssetResultPanel v-if="bulkResult" :result="bulkResult" />
      <div v-if="dryRunImpacts.length" data-testid="domain-dryrun-panel" style="margin-bottom: 12px">
        <Alert type="warning" show-icon :message="t('governance.domains.dryRunTitle')" />
        <ul>
          <li
            v-for="impact in dryRunImpacts"
            :key="impact.request?.id || impact.request?.fullyQualifiedName || impact.request?.name"
            :data-testid="`domain-dryrun-item-${impact.request?.id || impact.request?.name}`"
          >
            {{ impact.request?.fullyQualifiedName || impact.request?.name }}
            <span v-if="impact.message"> — {{ impact.message }}</span>
          </li>
        </ul>
        <Button
          type="primary"
          data-testid="domain-dryrun-confirm"
          :loading="dryRunSaving"
          @click="onConfirmDryRun"
        >
          {{ t('governance.domains.dryRunConfirm') }}
        </Button>
        <Button data-testid="domain-dryrun-cancel" style="margin-left: 8px" @click="onCancelDryRun">
          {{ t('crud.cancel') }}
        </Button>
      </div>
      <SmTable
        row-key="id"
        test-id="domain-assets-table"
        :columns="assetColumns"
        :data-source="assets"
        :pagination="false"
        size="small"
      >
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
      <p v-if="!assets.length" class="entity-detail__tab-lead">{{ t('governance.domains.noAssets') }}</p>
      </template>
    </template>
    <template #subdomains>
      <GenericTab v-if="widgetLayoutFor('subdomains') !== null" :layout="widgetLayoutFor('subdomains') ?? []" page-type="Domain">
        <template #widget="{ contentKey, widget }">
          <div v-if="contentKey === DetailWidgetKeys.DESCRIPTION && domain" data-testid="widget-description">
            <EntityDescriptionCell
              :description="domain.description"
              :entity-name="domain.displayName || domain.name"
              :has-edit-access="canEditDescription"
              :expanded="true"
              :remove-blur="true"
              :on-description-update="onDescriptionUpdate"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.OWNERS && domain" data-testid="widget-owners">
            <WidgetOwnersCell
              :owners="domain.owners"
              :options="catalog.owners"
              :has-edit-access="canEditOwners"
              :on-change="onOwnersChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.EXPERTS && domain" data-testid="widget-experts">
            <WidgetExpertsCell
              :experts="domain.experts"
              :options="catalog.owners"
              :has-edit-access="canEditOwners"
              :on-change="onExpertsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.DOMAIN_TYPE && domain" data-testid="widget-domain-type">
            <WidgetDomainTypeCell
              :domain-type="domain.domainType"
              :has-edit-access="canEditDomainType"
              :on-save="onDomainTypeUpdate"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.TAGS && domain" data-testid="widget-tags">
            <WidgetTagsCell
              tag-type="Classification"
              :tags="domain.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditTags"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.GLOSSARY_TERMS && domain" data-testid="widget-glossary-terms">
            <WidgetTagsCell
              tag-type="Glossary"
              :tags="domain.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditGlossaryTerms"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.TIER && domain" data-testid="widget-tier">
            <WidgetTierCell
              :tags="domain.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditTier"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.CERTIFICATION && domain" data-testid="widget-certification">
            <WidgetCertificationCell
              :certification-tag-fqn="domain.certification?.tagLabel?.tagFQN"
              :options="catalog.tags"
              :has-edit-access="canEditCertification"
              :on-change="onCertificationChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.CUSTOM_PROPERTIES" data-testid="widget-custom-properties">
            <AssetCustomPropertiesPanel
              :widget-settings="getCustomPropertiesWidgetSettings(widget?.config)"
              :defs="customProperties"
              :values="domain?.extension || {}"
              :error="customPropsError"
              entity-type="domain"
              :can-view="customPropsCanView"
              :can-edit="canEditCustomProperties"
              :on-property-save="onCustomPropertySave"
            />
          </div>
        </template>
      </GenericTab>
      <template v-else>
      <div class="entity-detail__tab-toolbar">
        <Segmented
          :value="subDomainView"
          :options="subDomainViewOptions"
          data-testid="subdomains-view-toggle"
          @update:value="selectedSubDomainView = $event as PageViewMode"
        />
      </div>
      <EntityCardGrid
        v-if="subDomainView === 'card' && (domain?.children?.length ?? 0) > 0"
        :items="subDomainCardItems"
        test-id="subdomains-cards"
        @open="(id) => openSubDomain((domain?.children ?? []).find((child) => (child.id ?? child.fullyQualifiedName ?? child.name) === id) as EntityRef)"
      />
      <SmTable
        v-else
        row-key="id"
        test-id="domain-subdomains-table"
        :columns="subDomainColumns"
        :data-source="domain?.children ?? []"
        :pagination="false"
        size="small"
      >
        <template #bodyCell="{ column, record }">
          <template v-if="column.key === 'name'">
            <a
              v-if="(record as EntityRef).id"
              href="#"
              @click.prevent="openSubDomain(record as EntityRef)"
            >
              {{ entityLabel(record as EntityRef) }}
            </a>
            <span v-else>{{ entityLabel(record as EntityRef) }}</span>
          </template>
        </template>
      </SmTable>
      <p v-if="!(domain?.children?.length ?? 0)" class="entity-detail__tab-lead">
        {{ t('governance.domains.noSubDomains') }}
      </p>
      </template>
    </template>
    <template #activity_feed>
      <GenericTab v-if="widgetLayoutFor('activity_feed') !== null" :layout="widgetLayoutFor('activity_feed') ?? []" page-type="Domain">
        <template #widget="{ contentKey, widget }">
          <div v-if="contentKey === DetailWidgetKeys.DESCRIPTION && domain" data-testid="widget-description">
            <EntityDescriptionCell
              :description="domain.description"
              :entity-name="domain.displayName || domain.name"
              :has-edit-access="canEditDescription"
              :expanded="true"
              :remove-blur="true"
              :on-description-update="onDescriptionUpdate"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.OWNERS && domain" data-testid="widget-owners">
            <WidgetOwnersCell
              :owners="domain.owners"
              :options="catalog.owners"
              :has-edit-access="canEditOwners"
              :on-change="onOwnersChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.EXPERTS && domain" data-testid="widget-experts">
            <WidgetExpertsCell
              :experts="domain.experts"
              :options="catalog.owners"
              :has-edit-access="canEditOwners"
              :on-change="onExpertsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.DOMAIN_TYPE && domain" data-testid="widget-domain-type">
            <WidgetDomainTypeCell
              :domain-type="domain.domainType"
              :has-edit-access="canEditDomainType"
              :on-save="onDomainTypeUpdate"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.TAGS && domain" data-testid="widget-tags">
            <WidgetTagsCell
              tag-type="Classification"
              :tags="domain.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditTags"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.GLOSSARY_TERMS && domain" data-testid="widget-glossary-terms">
            <WidgetTagsCell
              tag-type="Glossary"
              :tags="domain.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditGlossaryTerms"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.TIER && domain" data-testid="widget-tier">
            <WidgetTierCell
              :tags="domain.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditTier"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.CERTIFICATION && domain" data-testid="widget-certification">
            <WidgetCertificationCell
              :certification-tag-fqn="domain.certification?.tagLabel?.tagFQN"
              :options="catalog.tags"
              :has-edit-access="canEditCertification"
              :on-change="onCertificationChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.CUSTOM_PROPERTIES" data-testid="widget-custom-properties">
            <AssetCustomPropertiesPanel
              :widget-settings="getCustomPropertiesWidgetSettings(widget?.config)"
              :defs="customProperties"
              :values="domain?.extension || {}"
              :error="customPropsError"
              entity-type="domain"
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
        entity-type="domain"
        :fqn="domain?.fullyQualifiedName || domain?.name || ''"
      />
    </template>
    <template #custom_properties>
      <GenericTab v-if="widgetLayoutFor('custom_properties') !== null" :layout="widgetLayoutFor('custom_properties') ?? []" page-type="Domain">
        <template #widget="{ contentKey, widget }">
          <div v-if="contentKey === DetailWidgetKeys.DESCRIPTION && domain" data-testid="widget-description">
            <EntityDescriptionCell
              :description="domain.description"
              :entity-name="domain.displayName || domain.name"
              :has-edit-access="canEditDescription"
              :expanded="true"
              :remove-blur="true"
              :on-description-update="onDescriptionUpdate"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.OWNERS && domain" data-testid="widget-owners">
            <WidgetOwnersCell
              :owners="domain.owners"
              :options="catalog.owners"
              :has-edit-access="canEditOwners"
              :on-change="onOwnersChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.EXPERTS && domain" data-testid="widget-experts">
            <WidgetExpertsCell
              :experts="domain.experts"
              :options="catalog.owners"
              :has-edit-access="canEditOwners"
              :on-change="onExpertsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.DOMAIN_TYPE && domain" data-testid="widget-domain-type">
            <WidgetDomainTypeCell
              :domain-type="domain.domainType"
              :has-edit-access="canEditDomainType"
              :on-save="onDomainTypeUpdate"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.TAGS && domain" data-testid="widget-tags">
            <WidgetTagsCell
              tag-type="Classification"
              :tags="domain.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditTags"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.GLOSSARY_TERMS && domain" data-testid="widget-glossary-terms">
            <WidgetTagsCell
              tag-type="Glossary"
              :tags="domain.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditGlossaryTerms"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.TIER && domain" data-testid="widget-tier">
            <WidgetTierCell
              :tags="domain.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditTier"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.CERTIFICATION && domain" data-testid="widget-certification">
            <WidgetCertificationCell
              :certification-tag-fqn="domain.certification?.tagLabel?.tagFQN"
              :options="catalog.tags"
              :has-edit-access="canEditCertification"
              :on-change="onCertificationChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.CUSTOM_PROPERTIES" data-testid="widget-custom-properties">
            <AssetCustomPropertiesPanel
              :widget-settings="getCustomPropertiesWidgetSettings(widget?.config)"
              :defs="customProperties"
              :values="domain?.extension || {}"
              :error="customPropsError"
              entity-type="domain"
              :can-view="customPropsCanView"
              :can-edit="canEditCustomProperties"
              :on-property-save="onCustomPropertySave"
            />
          </div>
        </template>
      </GenericTab>
      <template v-else>
      <div style="margin-bottom: 12px">
        <Button
          data-testid="edit-domain-custom-properties"
          :disabled="!domain || !canEditCustomFields || !customProperties.length"
          @click="propsOpen = true"
        >
          {{ t('asset.editCustomProperties') }}
        </Button>
      </div>
      <AssetCustomPropertiesPanel
        :defs="customProperties"
        :values="domain?.extension || {}"
        :error="customPropsError"
        entity-type="domain"
      :can-view="customPropsCanView"
      :can-edit="canEditCustomProperties"
      :on-property-save="onCustomPropertySave"
      />
      </template>
    </template>

    <template #data_products>
      <div data-testid="domain-data-products-tab">
        <SmTable
          :loading="domainProductsLoading"
          :data-source="domainProducts"
          :columns="[
            { title: t('crud.name'), dataIndex: 'name', key: 'name' },
            { title: t('crud.description'), dataIndex: 'description', key: 'description' },
          ]"
          row-key="id"
          test-id="domain-data-products-table"
        >
          <template #bodyCell="{ column, record }">
            <template v-if="column.key === 'name'">
              <a
                href="#"
                :data-testid="`domain-data-product-${(record as DataProduct).id}`"
                @click.prevent="router.push({ name: 'governance-data-product', params: { fqn: (record as DataProduct).fullyQualifiedName || (record as DataProduct).name || (record as DataProduct).id } })"
              >
                {{ entityLabel(record as DataProduct) }}
              </a>
            </template>
          </template>
        </SmTable>
      </div>
    </template>
    <template #data_observability>
      <GenericTab v-if="widgetLayoutFor('data_observability') !== null" :layout="widgetLayoutFor('data_observability') ?? []" page-type="Domain">
        <template #widget="{ contentKey, widget }">
          <div v-if="contentKey === DetailWidgetKeys.DESCRIPTION && domain" data-testid="widget-description">
            <EntityDescriptionCell
              :description="domain.description"
              :entity-name="domain.displayName || domain.name"
              :has-edit-access="canEditDescription"
              :expanded="true"
              :remove-blur="true"
              :on-description-update="onDescriptionUpdate"
            />
          </div>
        </template>
      </GenericTab>
      <DataQualityDashboard
        v-if="domain"
        is-governance-view
        class-name="data-quality-governance-tab-wrapper"
        :initial-filters="domainDqInitialFilters"
      />
    </template>

  </EntityDetailShell>
  <AddAssetsModal
    :open="addAssetsOpen"
    :owner-name="domain?.displayName || domain?.name || ''"
    :existing-fqns="assets.map((a) => a.fullyQualifiedName || a.name)"
    @confirm="onConfirmAddAssets"
    @cancel="addAssetsOpen = false"
  />
  <CustomPropertiesEditModal
    :open="propsOpen"
    :defs="customProperties"
    :values="domain?.extension || {}"
    :saving="propsSaving"
    @save="onSaveCustomProperties"
    @cancel="propsOpen = false"
  />
  <FormModal
    :open="editOpen"
    :title="t('governance.domains.editTitle')"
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
      <Form.Item :label="t('governance.domains.type')" required>
        <Select v-model:value="editForm.domainType">
          <Select.Option v-for="type in DOMAIN_TYPES" :key="type" :value="type">{{ type }}</Select.Option>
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
        <Input v-model:value="styleForm.iconURL" data-testid="domain-style-icon" />
      </Form.Item>
      <Form.Item :label="t('label.color')">
        <Input v-model:value="styleForm.color" data-testid="domain-style-color" />
      </Form.Item>
    </Form>
  </FormModal>

</template>

<style scoped>
.entity-detail__tab-lead {
  color: var(--sm-text-secondary);
  margin-top: 12px;
}

.entity-detail__tab-toolbar {
  display: flex;
  justify-content: flex-end;
  margin-bottom: 12px;
}
</style>
