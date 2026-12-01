<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
import { computed, defineAsyncComponent, onMounted, reactive, ref, watch } from 'vue';
import { useI18n } from 'vue-i18n';
import { GLOSSARY_TERM_TAB_ALIASES, GlossaryTermTabs } from '@/composables/glossaryTabs';
import { useOfficialGlossaryTab } from '@/composables/useOfficialGlossaryTab';
import { useRouter } from 'vue-router';
import { Alert, Button, Checkbox, Dropdown, Empty, Form, Input, Menu, Select, Spin, Tabs, Tooltip, message } from 'ant-design-vue';
import { AlignRightOutlined, ClockCircleOutlined } from '@ant-design/icons-vue';
import StatItem from '@/components/shared/StatItem.vue';
import Voting from '@/components/entity/Voting.vue';
import { useAuthStore } from '@/stores/auth';
import { voteAsset, type VoteType } from '@/api/votes';
import { checkIfExpandViewSupported } from '@/composables/checkIfExpandViewSupported';

import SmRichTextEditor from '@/components/shared/SmRichTextEditor.vue';
import EntityDescriptionCell from '@/components/shared/EntityDescriptionCell.vue';
import WidgetCertificationTagCell from '@/components/shared/widgets/WidgetCertificationTagCell.vue';
import WidgetCustomPropertiesCell from '@/components/shared/widgets/WidgetCustomPropertiesCell.vue';
import WidgetDomainCell from '@/components/shared/widgets/WidgetDomainCell.vue';
import WidgetReviewerCell from '@/components/shared/widgets/WidgetReviewerCell.vue';
import WidgetTagsCell from '@/components/shared/widgets/WidgetTagsCell.vue';
import WidgetTierCell from '@/components/shared/widgets/WidgetTierCell.vue';
import WidgetWorkflowHistoryCell from '@/components/shared/widgets/WidgetWorkflowHistoryCell.vue';
import { useEntityPermissions } from '@/composables/useEntityPermissions';
import { usePermissionStore } from '@/stores/permissions';
import FormModal from '@/components/shared/FormModal.vue';
import { lineageLocation, openSearchHit } from '@/catalog/entityRoutes';
import { splitFqn, unquoteFqnPart } from '@/catalog/fqn';
import { DetailWidgetKeys } from '@/catalog/detailWidgetDispatch';
import GenericTab from '@/components/customize/GenericTab.vue';
import DataQualityDashboard from '@/features/quality/DataQualityDashboard.vue';
import { resolveWidgetLayout, isLargeWidget } from '@/composables/customizeWidgetLayout';
import { findCustomizedTabEntry, getDetailsTabWithNewLabel, useCustomPages } from '@/composables/useCustomPages';
import { isUnconditionalMountTab, isWidgetLayoutTab } from '@/views/admin/persona/editors/customizePageData';
import type { WidgetConfig } from '@/views/admin/persona/editors/customizeTypes';
import { createGlossaryTerm, deleteGlossaryTerm, getGlossaryTerm, listGlossaryTerms, patchGlossaryTerm, updateGlossaryTerm } from '@/api/glossaryTerms';
import { setFieldPatch } from '@/admin/jsonPatch';
import GovernanceManageMenu, { type GovernanceManageMenuItem } from '@/components/governance/GovernanceManageMenu.vue';
import EntityStyleModal from '@/components/governance/EntityStyleModal.vue';
import RenameDisplayNameModal from '@/components/governance/RenameDisplayNameModal.vue';
import { searchAssets } from '@/api/search';
import { getGlossaryTermAssetsQueryFilter, getQueryFilterToExcludeTerm } from '@/catalog/glossaryTermAssets';
import { listRelationshipTypes, type RelationshipType } from '@/api/relationshipTypes';
import {
  referencesPatch,
  relatedTermsPatch,
  synonymsPatch,
  termOwnersPatch,
} from '@/governance/assetPatch';
import type { TermRelationInput } from '@/governance/glossaryTermWidgets';
import WidgetSynonymsCell from '@/components/shared/widgets/WidgetSynonymsCell.vue';
import WidgetRelatedTermsCell from '@/components/shared/widgets/WidgetRelatedTermsCell.vue';
import WidgetReferencesCell from '@/components/shared/widgets/WidgetReferencesCell.vue';
import WidgetOwnerCell from '@/components/shared/widgets/WidgetOwnerCell.vue';
import { listCustomProperties } from '@/api/customProperties';
import { listEntityActivity } from '@/api/activity';
import { listConversations } from '@/api/conversations';
import { latestGovernanceVersionPath } from '@/api/governanceVersions';
import { getGlossaryTermVersionPath } from '@/catalog/versionPaths';
import AssetsTabs from '@/features/governance/AssetsTabs.vue';
import AssetSelectionModal from '@/features/governance/AssetSelectionModal.vue';
import GlossaryTermTab from '@/features/governance/GlossaryTermTab.vue';
import ExplorePreview from '@/features/explore/ExplorePreview.vue';
import ActivityFeedTab from '@/features/activity/ActivityFeedTab.vue';
import AssetCustomPropertiesPanel from '@/features/crud/AssetCustomPropertiesPanel.vue';
import CustomPropertiesEditModal from '@/features/crud/CustomPropertiesEditModal.vue';
import OntologyTermRelationsGraph from '@/features/ontology/OntologyTermRelationsGraph.vue';
import EntityHeaderTitle from '@/components/shared/EntityHeaderTitle.vue';
import EntityStatusBadge from '@/components/shared/EntityStatusBadge.vue';
import EntityStyleIcon from '@/components/shared/EntityStyleIcon.vue';
import GlossaryTermIcon from '@/components/shared/GlossaryTermIcon.vue';
import LearningIcon from '@/components/shared/LearningIcon.vue';
import SmBreadcrumb, { type SmBreadcrumbItem } from '@/components/shared/SmBreadcrumb.vue';
import DomainMismatchAlert from '@/components/common/DomainMismatchAlert.vue';
import { confirmDelete } from '@/features/crud/confirmDelete';
import {
  domainsPatch,
  entityRefsPatch,
  extensionPatch,
  tagsPatch,
  type TagLabelInput,
} from '@/governance/assetPatch';
import { loadGovernanceCatalog, type GovernanceCatalog } from '@/governance/catalogOptions';
import { entityLabel } from '@/features/crud/paging';
import { toEntityLink } from '@/quality/entityLink';
import type { EntityDetailTab } from '@/features/crud/types';
import type { DqDashboardChartFilters } from '@/quality/dashboard';
import type { ActivityEvent, Conversation, CustomPropertyDef } from '@/types/collaboration';
import type { EntityRef, SearchHit } from '@/types/api';
import type { GlossaryTerm, TermReference } from '@/types/governance';

const ChangeParentHierarchyModal = defineAsyncComponent(
  () => import('@/components/governance/ChangeParentHierarchyModal.vue'),
);

const props = defineProps<{ id: string; embedded?: boolean }>();
const router = useRouter();
const { t } = useI18n();
const permissionStore = usePermissionStore();
const loading = ref(false);
const errorMessage = ref('');
const term = ref<GlossaryTerm | null>(null);
const siblings = ref<GlossaryTerm[]>([]);
const relationTypes = ref<RelationshipType[]>([]);
const { activeTab } = useOfficialGlossaryTab(GlossaryTermTabs.OVERVIEW, GLOSSARY_TERM_TAB_ALIASES);

const isTabExpanded = ref(false);
function toggleTabExpanded(): void {
  isTabExpanded.value = !isTabExpanded.value;
}
const isExpandViewSupported = computed(() =>
  checkIfExpandViewSupported('GlossaryTerm', activeTab.value, tabs.value[0]?.key),
);
const currentUserId = computed(() => useAuthStore().user?.id);

async function onUpdateVote(updatedVoteType: VoteType): Promise<void> {
  if (!term.value) {
    return;
  }
  try {
    await voteAsset('glossaryTerm', term.value.id, updatedVoteType);
    term.value = await getGlossaryTerm(term.value.id);
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('crud.loadFailed'));
  }
}

const activity = ref<ActivityEvent[]>([]);
const conversations = ref<Conversation[]>([]);
const collaborationError = ref('');
const customProperties = ref<CustomPropertyDef[]>([]);
const customPropsError = ref('');
const propsOpen = ref(false);
const propsSaving = ref(false);
const editOpen = ref(false);
const editKey = ref(0);
const descriptionEditorRef = ref<{ getEditorContent: () => string } | null>(null);
const saving = ref(false);

/**
 * D-4: the composable fetches the term's permissions by FQN and derives
 * the flags (deleted-gated). A fetch failure is toasted once via the
 * error watcher; the flags stay all-false (fail-closed).
 */
const termPermissions = useEntityPermissions(
  'glossaryTerm',
  () => term.value?.fullyQualifiedName || term.value?.name || '',
  { deleted: () => term.value?.deleted === true },
);
const canEditDescription = computed(() => termPermissions.canEditDescription.value);
/**
 * D-4 header gates (pin DataAssetsHeader): the edit modal writes
 * displayName/description/relatedTerms, so it is the OR of those field
 * flags (relatedTerms ride on EditGlossaryTerms); delete is the
 * soft-delete action, so it additionally requires !deleted. The P1
 * admin line ORs in on top of both.
 */
const canEditTerm = computed(
  () =>
    permissionStore.isAdminUser ||
    termPermissions.canEditDescription.value ||
    termPermissions.canEditDisplayName.value ||
    termPermissions.can('EditGlossaryTerms'),
);
const canRenameTerm = computed(
  () => permissionStore.isAdminUser || termPermissions.canEditDisplayName.value,
);
const isRenameOpen = ref(false);
const isStyleOpen = ref(false);
const isChangeParentOpen = ref(false);
const canDeleteTerm = computed(
  () =>
    term.value?.deleted !== true &&
    (permissionStore.isAdminUser || termPermissions.canDelete.value),
);
/**
 * D-2 batch 5a widget gates (P1 both lines, `isAdminUser ||` on top of
 * the derived flag; the flags are deleted-gated by the
 * `useEntityPermissions` deleted callback above, and fail closed while
 * the permission fetch resolves). The Owner gate is pin's documented
 * exception (A8 §2.3): the raw `EditOwners || EditAll` read, no
 * derivation, no deleted gate.
 */
const canEditAllTerm = computed(
  () => permissionStore.isAdminUser || termPermissions.canEditAll.value,
);
const canEditGlossaryTermsTerm = computed(
  () => permissionStore.isAdminUser || termPermissions.can('EditGlossaryTerms'),
);
const canEditOwnerTerm = computed(
  () =>
    permissionStore.isAdminUser ||
    termPermissions.permissions.value.EditOwners === true ||
    termPermissions.permissions.value.EditAll === true,
);
/**
 * Custom-properties read gate (official GlossaryTermsV1:
 * viewCustomPropertiesPermission is the derived canViewCustomFields
 * flag): null while the term or the permission fetch is still
 * resolving, so the panel renders nothing instead of flashing the
 * table or the placeholder.
 */
const customPropsCanView = computed<boolean | null>(() =>
  !term.value || termPermissions.isLoading.value ? null : termPermissions.can('ViewCustomFields'),
);
/**
 * Pin GlossaryTermUtils buildCustomPropertiesTab: hasEditAccess is
 * EditAll || EditCustomFields, and the term page has no version view.
 * Deleted-gating comes from the derived flags, as for every edit flag.
 */
const canEditCustomProperties = computed(
  () => termPermissions.canEditAll.value || termPermissions.can('EditCustomFields'),
);

// B-15 G-1: the pin ASSETS tab (GlossaryTermUtils buildAssetsTab,
// GlossaryTermsV1). The count is the ES hit total for the term query
// filter (page size 0), and the add/remove flows mirror the Tag lane's
// AssetsTabs wiring (see its BENCHMARK D-G1-1..D-G1-9).
const assetModalVisible = ref(false);
const previewAsset = ref<SearchHit | undefined>();
const assetCount = ref<number | undefined>(undefined);
const assetsTabRef = ref<{ refreshAssets: () => void } | null>(null);

/**
 * Pin GlossaryTermsV1 assetPermissions (GlossaryTermsV1.component.tsx:
 * 105-112): the term's own Create/EditAll, direct-read, when the term
 * is Approved — otherwise MOCK_GLOSSARY_NO_PERMISSIONS (all false).
 * The flags come from the same getDerivedPermissionFlags aperture as
 * the Tag lane (D-G1-1).
 */
/** Official glossaryTermStatus: selectedData.entityStatus ?? Approved. */
const termEntityStatus = computed(() => term.value?.status ?? 'Approved');

const glossaryTermCreatePermission = ref(false);
async function loadGlossaryTermCreatePermission(): Promise<void> {
  try {
    const ops = await permissionStore.getResourcePermission('glossaryTerm');
    glossaryTermCreatePermission.value = ops.Create === true;
  } catch {
    glossaryTermCreatePermission.value = false;
  }
}
/** Official createButtons: (permissions.Create || createGlossaryTermPermission) && status Approved. */
const canAddOnTerm = computed(
  () =>
    (termPermissions.canCreate.value || glossaryTermCreatePermission.value) &&
    termEntityStatus.value === 'Approved',
);

const assetPermissions = computed(() => ({
  Create: termEntityStatus.value === 'Approved' && termPermissions.canCreate.value,
  EditAll: termEntityStatus.value === 'Approved' && termPermissions.canEditAll.value,
}));
/**
 * Pin GlossaryTermUtils getAddDisabledMessage (GlossaryTermUtils.tsx:
 * 127-141): Draft/InReview terms cannot take assets yet, terminal
 * statuses cannot take them at all; Approved has no message. The
 * status word is the raw status string (D-G1-9).
 */
const assetsAddDisabledMessage = computed(() => {
  const status = term.value?.status ?? 'Approved';
  if (status === 'Draft' || status === 'InReview') {
    return t('message.assets-add-disabled-term-status', { status });
  }
  if (status !== 'Approved') {
    return t('message.assets-add-restricted-term-status', { status });
  }
  return undefined;
});
/** Pin getQueryFilterToExcludeTerm (GlossaryPureUtils.ts:85-113). */
const assetModalQueryFilter = computed(() =>
  term.value?.fullyQualifiedName
    ? JSON.stringify(getQueryFilterToExcludeTerm(term.value.fullyQualifiedName))
    : undefined,
);

/**
 * Pin GlossaryTermsV1 fetchClassificationTagAssets equivalent: the tab
 * count is the ES hit total for the term query filter (page size 0).
 * A zero total clears the preview panel; a failed fetch toasts and
 * leaves the count unknown (pill hidden), it must not masquerade as
 * "no assets" (D-G1-3).
 */
async function fetchAssetCount(): Promise<void> {
  const fqn = term.value?.fullyQualifiedName || term.value?.name;
  if (!fqn) {
    assetCount.value = 0;
    return;
  }
  try {
    const result = await searchAssets('', 0, 0, {
      index: 'all',
      query_filter: JSON.stringify(getGlossaryTermAssetsQueryFilter(fqn)),
    });
    assetCount.value = result.total ?? 0;
    if (assetCount.value === 0) {
      previewAsset.value = undefined;
    }
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('crud.loadFailed'));
  }
}

function handleAssetClick(hit: SearchHit | undefined): void {
  previewAsset.value = hit;
}

const createTermOpen = ref(false);
const creatingTerm = ref(false);
const termForm = reactive({
  name: '',
  displayName: '',
  description: '',
  parent: undefined as string | undefined,
  mutuallyExclusive: false,
});

function resetTermForm(): void {
  termForm.name = '';
  termForm.displayName = '';
  termForm.description = '';
  termForm.parent = undefined;
  termForm.mutuallyExclusive = false;
}

/** Official onAddGlossaryTerm(selectedData): open create with the current term as parent. */
function openCreateTerm(parent?: { fullyQualifiedName?: string; name?: string } | null): void {
  resetTermForm();
  termForm.parent = parent?.fullyQualifiedName || parent?.name;
  createTermOpen.value = true;
}

function onTermAddMenu(info: { key: string | number }): void {
  if (info.key === 'assets') {
    handleAddAsset();
    return;
  }
  if (info.key === 'term') {
    openCreateTerm(term.value);
  }
}

async function onCreateChildTerm(): Promise<void> {
  const current = term.value;
  const glossaryName = current?.glossary?.fullyQualifiedName || current?.glossary?.name;
  if (!glossaryName) {
    return;
  }
  creatingTerm.value = true;
  try {
    const createdName = termForm.name.trim();
    await createGlossaryTerm({
      glossary: glossaryName,
      name: createdName,
      description: termForm.description.trim(),
      displayName: termForm.displayName.trim() || undefined,
      parent: termForm.parent,
      mutuallyExclusive: termForm.mutuallyExclusive,
    });
    createTermOpen.value = false;
    resetTermForm();
    message.success(t('governance.glossaries.termCreated', { name: createdName }));
    await load();
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('governance.glossaries.termCreateFailed'));
  } finally {
    creatingTerm.value = false;
  }
}

function handleAddAsset(): void {
  assetModalVisible.value = true;
}

/** Pin GlossaryTermsV1 handleAssetSave (GlossaryTermsV1.component.tsx:171-175). */
function handleAssetSave(): void {
  assetModalVisible.value = false;
  void fetchAssetCount();
  assetsTabRef.value?.refreshAssets();
  if (activeTab.value !== 'assets') {
    activeTab.value = 'assets';
  }
}

function handlePreviewOpen(hit: SearchHit): void {
  if (!openSearchHit((to) => router.push(to), hit)) {
    previewAsset.value = hit;
  }
}

// D25: the preview lineage entry navigates to the lineage page for the hit.
function handlePreviewLineage(hit: SearchHit): void {
  if (hit.fullyQualifiedName) {
    void router.push(lineageLocation(hit.entityType, hit.fullyQualifiedName));
  }
}

/**
 * D-2 batch 2 widget-cell gates (P1 dual line): each action gate ORs
 * `isAdminUser` with the derived flag — never only one. The composable
 * exposes only the named flags it owns; the rest go through its generic
 * `can(op)` escape hatch, which applies the same prioritization and
 * deleted gating.
 *
 * GlossaryTerm Owner is the A8 §0.2 official exception, kept verbatim:
 * pin reads the raw `permissions?.EditOwners || permissions?.EditAll`
 * (no derivation, no deleted gate) — here as `isAdminUser || (raw
 * EditOwners || raw EditAll)` from the composable's `permissions` ref.
 */
const catalog = ref<GovernanceCatalog>({ owners: [], tags: [], domains: [] });
const canEditTags = computed(() => permissionStore.isAdminUser || termPermissions.can('EditTags'));
const canEditGlossaryTerms = computed(
  () => permissionStore.isAdminUser || termPermissions.can('EditGlossaryTerms'),
);
const canEditDomains = computed(() => permissionStore.isAdminUser || termPermissions.can('EditDomains'));
const canEditTier = computed(() => permissionStore.isAdminUser || termPermissions.can('EditTier'));
const canEditReviewers = computed(
  () => permissionStore.isAdminUser || termPermissions.can('EditReviewers'),
);
const canEditCertification = computed(
  () => permissionStore.isAdminUser || termPermissions.can('EditCertification'),
);
const canEditCustomPropertiesCell = computed(
  () => permissionStore.isAdminUser || canEditCustomProperties.value,
);
watch(
  () => termPermissions.error.value,
  (error) => {
    if (error) {
      message.error(error instanceof Error ? error.message : t('crud.loadFailed'));
    }
  },
);
const editForm = reactive({
  displayName: '',
  description: '',
  relatedTermFqns: [] as string[],
});

const breadcrumbs = computed<SmBreadcrumbItem[]>(() => {
  const current = term.value;
  const fqn = current?.fullyQualifiedName || current?.name || '';
  const parts = fqn ? splitFqn(fqn) : [];
  const items: SmBreadcrumbItem[] = [
    {
      label: t('label.glossary-plural'),
      routeName: parts[0] ? 'glossary-official' : 'governance-glossaries',
      routeParams: parts[0] ? { fqn: parts[0] } : undefined,
    },
  ];
  const acc: string[] = [];
  for (const part of parts.slice(0, -1)) {
    acc.push(part);
    items.push({
      label: unquoteFqnPart(part),
      routeName: 'glossary-official',
      routeParams: { fqn: acc.join('.') },
    });
  }
  items.push({ label: entityLabel(current) || t('terms.fallback') });
  return items;
});

const currentTab = computed(() => {
  if (activeTab.value && tabs.value.some((tab) => tab.key === activeTab.value)) {
    return activeTab.value;
  }
  return tabs.value[0]?.key || '';
});

// B-7 customized tab list: the official rendered seven
// (GlossaryTermUtils base six + the ClassBase data-observability tab),
// replaced by the selected persona's GlossaryTerm page
// (official `getDetailsTabWithNewLabel` — see `useCustomPages.ts`).
// No tab is preserved: every rendered key matches a GlossaryTerm
// TabsId exactly, so a customization can remove any of them.
const { customizedPage } = useCustomPages('GlossaryTerm');

const tabs = computed<EntityDetailTab[]>(() =>
  getDetailsTabWithNewLabel(
    [
      { key: 'overview', label: t('asset.tabs.overview'), testId: 'term-tab-overview' },
      {
        key: 'glossary_terms',
        label: t('asset.tabs.glossaryTerms'),
        testId: 'term-tab-glossary-terms',
        count: term.value?.childrenCount,
      },
      { key: 'assets', label: t('asset.tabs.assets'), testId: 'term-tab-assets', count: assetCount.value },
      { key: 'activity_feed', label: t('asset.tabs.activityFeed'), testId: 'term-tab-activity-feed' },
      { key: 'relations_graph', label: t('asset.tabs.relationsGraph'), testId: 'term-tab-relations-graph' },
      { key: 'custom_properties', label: t('asset.tabs.customProperties'), testId: 'term-tab-custom-properties' },
      {
        key: 'data_observability',
        label: t('asset.tabs.dataObservability'),
        testId: 'term-tab-data-observability',
      },
    ],
    customizedPage.value?.tabs,
  ),
);

// B-15: pin GlossaryTermClassBase (utils/Glossary/GlossaryTermClassBase.ts):
// the DQ tab mounts DataQualityDashboard with hiddenFilters
// ['glossaryTerms'] and initialFilters {glossaryTerms: [termFqn]}. Pin
// appends the tab only outside the version view; this view has no
// version mode (versions open on a separate route), so it mounts
// directly.
const termDqInitialFilters = computed<DqDashboardChartFilters | undefined>(() => {
  const fqn = term.value?.fullyQualifiedName;
  return fqn ? { glossaryTerms: [fqn] } : undefined;
});

// Widget layer (B-8, batch 6 mount-gate convergence): the widget grid
// mounts on this page type's widget-layout tab (GlossaryTerm:
// overview — only buildOverviewTab mounts GenericTab officially;
// every other tab renders fixed children) — with the default layout
// when no customized page exists (the official
// getLayoutFromCustomizedPage default branch), because the overview
// tab is an unconditional-mount tab (`isUnconditionalMountTab`,
// verified against pin: the overview default layout's widgets are all
// dispatched by this view's chains and the default panel's content
// rows — description, related terms — are covered by the grid; the
// name/fqn/glossary rows are shell chrome and the read-only parent
// row has no pin overview-tab equivalent). When a customized page
// exists, the grid renders the entry's resolved layout. The
// unconditional branch fires only for the mount slot key: the same
// function also gates the data_observability slot, which is not a
// mount tab and keeps its fixed DataQualityDashboard. The editor
// saves ALL tabs with layout: [] on the non-mount ones, so entry
// resolution alone would blank every other tab; non-mount tabs
// always keep their existing panels. The entry's own id — never the
// rendered key — is passed to the layout resolver, because the
// official lookup matches tab entries by id only
// (`customizeWidgetLayout.ts`).
// Dispatch-resolvable keys with no branch in this view's widget chains,
// absent on purpose, so their cells stay empty (same disclosure format
// as AssetDetailView): DATA_PRODUCTS — the GlossaryTerm spec carries it,
// but GLOSSARY_TERM_FIELDS does not request it and `mapTerm` does not
// map it, so there is no supporting data; EXPERTS — the GlossaryTerm spec carries no such field;
// KNOWLEDGE_ARTICLE — no knowledge-article data source exists in
// the product. OWNERS never surfaces as a content key here: the
// GlossaryTerm OWNER startsWith check resolves `KnowledgePanel.Owners`
// to OWNER (see `detailWidgetDispatch.ts`), so the OWNER branch covers
// it. LEFT_PANEL is structural, not a missing branch: GenericTab
// renders the panel's children and never offers the panel itself to
// the slot.
function widgetLayoutFor(tabKey: string): WidgetConfig[] | null {
  const entry = findCustomizedTabEntry(customizedPage.value?.tabs, tabKey);
  // Batch 6 mount-gate convergence: the official tab id for this slot
  // (the entry's id when customized, the mount tab id otherwise).
  const tabId = entry?.id ?? 'overview';
  // A flipped mount tab mounts the grid with the default layout when
  // no customized entry exists (official getLayoutFromCustomizedPage
  // default branch); an unflipped tab keeps the legacy default pane.
  // Only the mount slot may take the unconditional branch — this
  // function also gates the data_observability slot, and without the
  // slot check that tab would mount the overview default grid when no
  // entry exists.
  if (!entry && (tabKey !== 'overview' || !isUnconditionalMountTab('GlossaryTerm', tabId))) {
    return null;
  }
  if (entry && (!entry.id || !isWidgetLayoutTab('GlossaryTerm', entry.id))) {
    return null;
  }
  return resolveWidgetLayout('GlossaryTerm', tabId, customizedPage.value);
}

async function load(): Promise<void> {
  loading.value = true;
  errorMessage.value = '';
  previewAsset.value = undefined;
  assetCount.value = undefined;
  try {
    term.value = await getGlossaryTerm(props.id);
    void fetchAssetCount();
    const glossaryId = term.value.glossary?.id;
    if (glossaryId) {
      siblings.value = (await listGlossaryTerms({ glossary: glossaryId, limit: 100 })).data;
    } else {
      siblings.value = [];
    }
    const fqn = term.value.fullyQualifiedName || term.value.name;
    try {
      const [activityPage, conversationPage] = await Promise.all([
        listEntityActivity('glossaryTerm', fqn),
        listConversations({ entityLink: toEntityLink('glossaryTerm', fqn), limit: 20 }),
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
      customProperties.value = await listCustomProperties('glossaryTerm');
      customPropsError.value = '';
    } catch (error) {
      customProperties.value = [];
      customPropsError.value = error instanceof Error ? error.message : t('crud.loadFailed');
    }
  } catch (error) {
    term.value = null;
    activity.value = [];
    conversations.value = [];
    errorMessage.value = error instanceof Error ? error.message : t('terms.loadFailed');
  } finally {
    loading.value = false;
  }
}

async function onOpenVersions(): Promise<void> {
  const targetId = term.value?.id ?? props.id;
  if (!targetId) {
    return;
  }
  try {
    const path = await latestGovernanceVersionPath('term', targetId, (version) => getGlossaryTermVersionPath(targetId, version));
    if (!path) {
      message.info(t('asset.versionsEmpty'));
      return;
    }
    await router.push(path);
  } catch {
    message.error(t('asset.versionsFailed'));
  }
}

function openEdit(): void {
  if (!term.value) {
    return;
  }
  editForm.displayName = term.value.displayName || '';
  editForm.description = term.value.description || '';
  editForm.relatedTermFqns = term.value.relatedTerms
    .map((item) => item.fullyQualifiedName || item.name)
    .filter(Boolean);
  // Rebuild the rich-text editor so it opens on the current description.
  editKey.value += 1;
  editOpen.value = true;
}

async function onSave(): Promise<void> {
  if (!term.value?.glossary) {
    message.error(t('terms.missingGlossary'));
    return;
  }
  saving.value = true;
  try {
    await updateGlossaryTerm({
      glossary: term.value.glossary.fullyQualifiedName || term.value.glossary.name,
      name: term.value.name,
      description: descriptionEditorRef.value?.getEditorContent()?.trim() ?? editForm.description.trim(),
      displayName: editForm.displayName.trim() || undefined,
      parent: term.value.parent?.fullyQualifiedName || term.value.parent?.name,
      relatedTerms: editForm.relatedTermFqns,
    });
    editOpen.value = false;
    message.success(t('terms.updated'));
    await load();
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('crud.updateFailed'));
  } finally {
    saving.value = false;
  }
}

/** Domain pattern: patch the extension back, then reload the term. */
async function onSaveCustomProperties(next: Record<string, unknown>): Promise<void> {
  if (!term.value) {
    return;
  }
  propsSaving.value = true;
  try {
    await patchGlossaryTerm(term.value.id, extensionPatch(term.value.extension, next));
    propsOpen.value = false;
    message.success(t('asset.propsUpdated'));
    await load();
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('asset.updateFailed'));
  } finally {
    propsSaving.value = false;
  }
}

/**
 * D-3 description-cell save: the same full-body PUT as onSave, built
 * from the loaded entity (not the edit form, which is only populated
 * while the page modal is open). Throws on failure so the cell keeps
 * its editor open.
 */
async function onDescriptionUpdate(description: string): Promise<void> {
  if (!term.value?.glossary) {
    message.error(t('terms.missingGlossary'));
    return;
  }
  await updateGlossaryTerm({
    glossary: term.value.glossary.fullyQualifiedName || term.value.glossary.name,
    name: term.value.name,
    description,
    displayName: term.value.displayName || undefined,
    parent: term.value.parent?.fullyQualifiedName || term.value.parent?.name,
    relatedTerms: term.value.relatedTerms
      .map((item) => item.fullyQualifiedName || item.name)
      .filter(Boolean),
  });
  message.success(t('terms.updated'));
  await load();
}

/**
 * D-2 batch 2 widget-cell saves: each is one field's JSON Patch
 * (governance saves go through PATCH, not the full PUT — the
 * CreateGlossaryTermRequest body does not carry these fields, so a PUT
 * would drop them). Each throws on failure so the cell keeps its
 * editor open.
 */
async function onTagsChange(tags: TagLabelInput[]): Promise<void> {
  if (!term.value) {
    return;
  }
  await patchGlossaryTerm(term.value.id, tagsPatch(term.value.tags, tags));
  message.success(t('terms.updated'));
  await load();
}

/**
 * D-2 batch 5a widget saves: one JSON Patch op per field (pin
 * `onUpdate({...term, <field>})` shape; the product's full-PUT request
 * type carries none of these fields, so the patch path applies per
 * B2 §0.1). Each throws on failure so the cell keeps its editor open.
 */
function openTerm(child: EntityRef): void {
  if (!child.id) {
    return;
  }
  void router.push({ name: 'governance-term', params: { id: child.id } });
}

async function onSynonymsSave(synonyms: string[]): Promise<void> {
  if (!term.value) {
    return;
  }
  await patchGlossaryTerm(term.value.id, synonymsPatch(term.value.synonyms, synonyms));
  message.success(t('terms.updated'));
  await load();
}

async function onRelatedTermsSave(relations: TermRelationInput[]): Promise<void> {
  if (!term.value) {
    return;
  }
  await patchGlossaryTerm(term.value.id, relatedTermsPatch(term.value.relatedTerms, relations));
  message.success(t('terms.updated'));
  await load();
}

async function onReviewersChange(reviewers: Array<{ id: string; type: 'user' | 'team' }>): Promise<void> {
  if (!term.value) {
    return;
  }
  await patchGlossaryTerm(term.value.id, entityRefsPatch('/reviewers', term.value.reviewers, reviewers));
  message.success(t('terms.updated'));
  await load();
}

async function onReferencesSave(references: TermReference[]): Promise<void> {
  if (!term.value) {
    return;
  }
  await patchGlossaryTerm(term.value.id, referencesPatch(term.value.references, references));
  message.success(t('terms.updated'));
  await load();
}

async function onDomainsChange(domainIds: string[]): Promise<void> {
  if (!term.value) {
    return;
  }
  await patchGlossaryTerm(term.value.id, domainsPatch(term.value.domains, domainIds));
  message.success(t('terms.updated'));
  await load();
}

async function onOwnerSave(owners: Array<{ id: string; type: string }>): Promise<void> {
  if (!term.value) {
    return;
  }
  await patchGlossaryTerm(term.value.id, termOwnersPatch(term.value.owners, owners));
  message.success(t('terms.updated'));
  await load();
}

async function onCustomPropertySave(name: string, value: unknown): Promise<void> {
  if (!term.value) {
    return;
  }
  const next = { ...(term.value.extension ?? {}) };
  if (value === undefined) {
    delete next[name];
  } else {
    next[name] = value;
  }
  await patchGlossaryTerm(term.value.id, extensionPatch(term.value.extension, next));
  message.success(t('asset.propsUpdated'));
  await load();
}

/** Sibling terms (excluding this term) for the related-terms picker. */
const siblingTermOptions = computed<EntityRef[]>(() =>
  siblings.value
    .filter((candidate) => candidate.id !== term.value?.id)
    .map((candidate) => ({
      id: candidate.id,
      name: candidate.name,
      displayName: candidate.displayName,
      type: 'glossaryTerm',
      fullyQualifiedName: candidate.fullyQualifiedName || candidate.name,
    })),
);

async function onDeleteTerm(): Promise<void> {
  if (!term.value) {
    return;
  }
  const confirmed = await confirmDelete({
    title: t('crud.deleteTitle'),
    content: t('crud.deleteConfirm', { name: term.value.displayName || term.value.name }),
    okText: t('crud.delete'),
    cancelText: t('crud.cancel'),
  });
  if (!confirmed) {
    return;
  }
  try {
    await deleteGlossaryTerm(term.value.id, { hardDelete: true, recursive: true });
    message.success(t('crud.deletedName', { name: term.value.displayName || term.value.name }));
    if (term.value.glossary?.id) {
      await router.push({ name: 'governance-glossary', params: { id: term.value.glossary.id } });
    } else {
      await router.push({ name: 'governance-glossaries' });
    }
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('crud.deleteFailed'));
  }
}

watch(
  () => props.id,
  () => {
    void load();
  },
);

onMounted(() => {
  void loadGlossaryTermCreatePermission();
  void load();
  // D-2 batch 5a: owner picker options and relationship types for the
  // widget cells. Failures leave the cells with empty options (the
  // owner picker then offers nothing; the relation-type picker falls
  // back to `relatedTo` inside the cell) instead of failing the page.
  void loadGovernanceCatalog()
    .then((loaded) => {
      catalog.value = loaded;
    })
    .catch(() => undefined);
  void listRelationshipTypes({ limit: 1000 })
    .then((page) => {
      relationTypes.value = page.data;
    })
    .catch(() => undefined);
});

async function onRenameTerm(payload: { name: string; displayName: string }): Promise<void> {
  if (!term.value) {
    return;
  }
  const previous = term.value.displayName;
  term.value = { ...term.value, displayName: payload.displayName };
  try {
    await patchGlossaryTerm(term.value.id, setFieldPatch('/displayName', previous, payload.displayName));
  } catch (error) {
    term.value = { ...term.value, displayName: previous };
    message.error(error instanceof Error ? error.message : t('crud.loadFailed'));
  }
}

async function onSaveTermStyle(style: import('@/types/governance').EntityStyle): Promise<void> {
  if (!term.value) {
    return;
  }
  const previous = term.value.style;
  term.value = { ...term.value, style };
  try {
    await patchGlossaryTerm(term.value.id, setFieldPatch('/style', previous, style));
  } catch (error) {
    term.value = { ...term.value, style: previous };
    message.error(error instanceof Error ? error.message : t('crud.loadFailed'));
  }
}

function onTermMoved(payload: { fullyQualifiedName?: string }): void {
  const fqn = payload.fullyQualifiedName;
  if (fqn) {
    void router.push({ name: 'glossary-official', params: { fqn } });
    return;
  }
  void load();
}

const manageMenuItems = computed<GovernanceManageMenuItem[]>(() => {
  if (!term.value) {
    return [];
  }
  const items: GovernanceManageMenuItem[] = [];
  if (canRenameTerm.value) {
    items.push({
      key: 'rename-button',
      id: 'rename-button',
      name: t('label.rename'),
      description: t('message.rename-entity', { entity: t('label.glossary-term') }),
      onClick: () => { isRenameOpen.value = true; },
    });
  }
  if (canEditAllTerm.value) {
    items.push(
      {
        key: 'edit-style-button',
        id: 'edit-style-button',
        name: t('label.style'),
        description: t('message.edit-entity-style-description', { entity: t('label.glossary-term') }),
        onClick: () => { isStyleOpen.value = true; },
      },
      {
        key: 'change-parent-button',
        id: 'change-parent-button',
        name: t('label.change-parent-entity', { entity: t('label.term') }),
        description: t('message.modify-hierarchy-entity-description', { entity: t('label.term') }),
        onClick: () => { isChangeParentOpen.value = true; },
      },
    );
  }
  if (canDeleteTerm.value) {
    items.push({
      key: 'delete-button',
      id: 'delete-button',
      name: t('label.delete'),
      description: t('message.delete-entity-type-action-description', { entityType: t('label.glossary-term') }),
      danger: true,
      onClick: () => { void onDeleteTerm(); },
    });
  }
  return items;
});

</script>

<template>
  <div class="glossary-term" data-testid="glossary-term-workspace">
    <Spin :spinning="loading">
      <Empty
        v-if="!loading && !term && !errorMessage"
        data-testid="entity-detail-empty"
        :description="t('crud.empty')"
      />
      <template v-else-if="term">
        <div class="glossary-term__header" data-testid="glossary-header">
          <SmBreadcrumb
            class="glossary-term__crumb"
            test-id="glossary-breadcrumb"
            :items="breadcrumbs"
          />
          <DomainMismatchAlert
            :entity-id="term.id"
            :domains="term.domains"
          />
          <div class="glossary-term__title-row">
            <EntityHeaderTitle
              :name="term.name"
              :display-name="term.displayName"
              :deleted="term.deleted === true"
            >
              <template #icon>
                <EntityStyleIcon :icon-value="term.style?.iconURL" :size="36">
                  <GlossaryTermIcon :size="36" data-testid="glossary-term-header-icon" />
                </EntityStyleIcon>
              </template>
              <template #badge>
                <EntityStatusBadge :status="termEntityStatus" />
              </template>
              <template #suffix>
                <LearningIcon page-id="glossaryTerm" />
              </template>
            </EntityHeaderTitle>
            <div class="glossary-term__header-actions">
      <Dropdown
        v-if="canAddOnTerm"
        key="term-add-menu"
        :trigger="['click']"
      >
        <Button
          type="primary"
          size="small"
          data-testid="glossary-term-add-button-menu"
        >
          {{ t('label.add') }}
        </Button>
        <template #overlay>
          <Menu data-testid="glossary-term-add-menu" @click="onTermAddMenu">
            <Menu.Item key="term">
              {{ t('label.glossary-term') }}
            </Menu.Item>
            <Menu.Item v-if="assetPermissions.Create && !assetsAddDisabledMessage" key="assets">
              {{ t('label.asset-plural') }}
            </Menu.Item>
          </Menu>
        </template>
      </Dropdown>
      <Voting
        v-if="term"
        key="term-voting"
        :votes="term.votes"
        :current-user-id="currentUserId"
        @update-vote="onUpdateVote"
      />
      <StatItem
        key="term-versions"
        :icon="ClockCircleOutlined"
        :count="term?.version ?? 0"
        :tooltip="t('label.version-plural-history')"
        test-id="version-button"
        :disabled="!term"
        @click="onOpenVersions"
      />
      <GovernanceManageMenu
        key="term-manage"
        :items="manageMenuItems"
        :entity-label="t('label.glossary-term')"
      />
            </div>
          </div>
        </div>

        <Alert v-if="errorMessage" type="error" show-icon :message="errorMessage" data-testid="entity-detail-error" />

        <Tabs
          v-if="tabs.length"
          data-testid="glossary-term-tabs"
          :active-key="currentTab"
          @change="(key: string | number) => (activeTab = String(key))"
        >
          <template #rightExtra>
            <Tooltip
              v-if="isExpandViewSupported"
              :title="isTabExpanded ? t('label.collapse') : t('label.expand')"
            >
              <Button
                type="text"
                size="small"
                data-testid="expand-tab-button"
                :aria-label="isTabExpanded ? t('label.collapse') : t('label.expand')"
                @click="toggleTabExpanded"
              >
                <AlignRightOutlined :class="{ 'term__expand-icon--expanded': isTabExpanded }" />
              </Button>
            </Tooltip>
          </template>
          <Tabs.TabPane v-for="tab in tabs" :key="tab.key" force-render>
            <template #tab>
              <span :data-testid="tab.testId" class="glossary-term-tab-label-anchor">
                <template v-if="tab.count !== undefined">
                  <span class="glossary-term-tab-label">{{ tab.label }}</span>
                  <span
                    class="glossary-term-tab-count"
                    :data-testid="tab.testId ? `${tab.testId}-count` : undefined"
                  >
                    {{ tab.count }}
                  </span>
                </template>
                <template v-else>{{ tab.label }}</template>
              </span>
            </template>
    <template v-if="tab.key === 'overview'">
      <GenericTab v-if="widgetLayoutFor('overview') !== null" :layout="widgetLayoutFor('overview') ?? []" page-type="GlossaryTerm" :is-tab-expanded="isTabExpanded">
        <template #widget="{ contentKey, widget }">
          <div v-if="contentKey === DetailWidgetKeys.DESCRIPTION && term" data-testid="widget-description">
            <EntityDescriptionCell
              :remove-blur="isLargeWidget(widget)"
              :description="term.description"
              :entity-name="term.displayName || term.name"
              :has-edit-access="canEditDescription"
              :on-description-update="onDescriptionUpdate"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.RELATED_TERMS && term" data-testid="widget-related-terms">
            <WidgetRelatedTermsCell
              :relations="term.relatedTerms"
              :relation-types="relationTypes"
              :term-options="siblingTermOptions"
              :has-edit-access="canEditGlossaryTermsTerm"
              :on-save="onRelatedTermsSave"
              :on-term-click="openTerm"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.OWNER && term" data-testid="widget-owner">
            <WidgetOwnerCell
              :owners="term.owners"
              :owner-options="catalog?.owners ?? []"
              :has-edit-access="canEditOwnerTerm"
              :on-save="onOwnerSave"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.TAGS && term" data-testid="widget-tags">
            <WidgetTagsCell
              tag-type="Classification"
              :tags="term.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditTags"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.GLOSSARY_TERMS && term" data-testid="widget-glossary-terms">
            <WidgetTagsCell
              tag-type="Glossary"
              :tags="term.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditGlossaryTerms"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.TIER && term" data-testid="widget-tier">
            <WidgetTierCell
              :tags="term.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditTier"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.CERTIFICATION && term" data-testid="widget-certification">
            <WidgetCertificationTagCell
              :tags="term.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditCertification"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.WORKFLOW_HISTORY && term" data-testid="widget-workflow-history">
            <WidgetWorkflowHistoryCell
              :glossary-term-fqn="term.fullyQualifiedName"
              :entity-status="term.status"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.SYNONYMS && term" data-testid="widget-synonyms">
            <WidgetSynonymsCell
              :synonyms="term.synonyms"
              :has-edit-access="canEditAllTerm"
              :on-save="onSynonymsSave"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.REFERENCES && term" data-testid="widget-references">
            <WidgetReferencesCell
              :references="term.references"
              :has-edit-access="canEditAllTerm"
              :on-save="onReferencesSave"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.REVIEWER && term" data-testid="widget-reviewer">
            <WidgetReviewerCell
              :reviewers="term.reviewers"
              :options="catalog.owners"
              :has-edit-access="canEditReviewers"
              :on-change="onReviewersChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.DOMAIN && term" data-testid="widget-domain">
            <WidgetDomainCell
              :domains="term.domains"
              :options="catalog.domains"
              :has-edit-access="canEditDomains"
              :on-change="onDomainsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.CUSTOM_PROPERTIES && term" data-testid="widget-custom-properties">
            <WidgetCustomPropertiesCell
              :defs="customProperties"
              :values="term.extension ?? {}"
              :error="customPropsError"
              entity-type="glossaryTerm"
              :can-view="customPropsCanView"
              :can-edit="canEditCustomPropertiesCell"
              :on-property-save="onCustomPropertySave"
            />
          </div>
        </template>
      </GenericTab>
    </template>
    <template v-else-if="tab.key === 'glossary_terms'">
      <!-- B-15 G-2: the pin terms tab (GlossaryTermUtils buildTermsTab):
           first-level children paged from the server, with nested
           lazy expansion and load-more (GlossaryTermTab). -->
      <GlossaryTermTab v-if="term" :term="term" />
    </template>
    <template v-else-if="tab.key === 'assets'">
      <!-- B-15 G-1: the pin ASSETS tab (AssetsTabs + EntitySummaryPanel
           in ResizablePanels). The preview panel is the product's
           ExplorePreview in a fixed split beside the list (D-G1-4). -->
      <div v-if="term" class="term-assets-tab-wrap" data-testid="term-assets-tab">
        <div class="term-assets-tab-list">
          <AssetsTabs
            ref="assetsTabRef"
            type="glossaryTerm"
            :entity-id="term.id"
            :entity-fqn="term.fullyQualifiedName || term.name"
            :permissions="assetPermissions"
            :asset-count="assetCount"
            :add-disabled-message="assetsAddDisabledMessage"
            :is-summary-panel-open="Boolean(previewAsset)"
            @add-asset="handleAddAsset"
            @asset-click="handleAssetClick"
            @remove-asset="handleAssetSave"
          />
        </div>
        <aside v-if="previewAsset" class="term-assets-tab-preview" data-testid="term-asset-preview">
          <div class="term-assets-tab-preview-head">
            <Button type="text" data-testid="term-asset-preview-close" @click="previewAsset = undefined">
              {{ t('crud.close') }}
            </Button>
          </div>
          <ExplorePreview :hit="previewAsset" @open="handlePreviewOpen" @open-lineage="handlePreviewLineage" />
        </aside>
      </div>
    </template>
    <template v-else-if="tab.key === 'activity_feed'">
      <ActivityFeedTab
        :active="activeTab === 'activity_feed' || activeTab === 'activity'"
        :activity="activity"
        :conversations="conversations"
        :collaboration-error="collaborationError"
        entity-type="glossaryTerm"
        :fqn="term?.fullyQualifiedName || term?.name || ''"
      />
    </template>
    <template v-else-if="tab.key === 'relations_graph'">
      <!-- B-15: fixed content — official OntologyExplorer scope="term"
           (GlossaryTermUtils buildRelationsGraphTab); the GenericTab +
           residual Empty are gone. The graph loads on first activation
           (see OntologyTermRelationsGraph `active`). -->
      <OntologyTermRelationsGraph
        v-if="term"
        scope="term"
        :entity-id="term.id"
        :glossary-id="term.glossary?.id"
        :glossary-fqn="term.glossary?.fullyQualifiedName"
        height="100%"
        :active="activeTab === 'relations_graph'"
      />
    </template>
    <template v-else-if="tab.key === 'custom_properties'">
      <div style="margin-bottom: 12px">
        <Button
          data-testid="edit-term-custom-properties"
          :disabled="!term || !canEditCustomProperties || !customProperties.length"
          @click="propsOpen = true"
        >
          {{ t('asset.editCustomProperties') }}
        </Button>
      </div>
      <AssetCustomPropertiesPanel
        :defs="customProperties"
        :values="term?.extension || {}"
        :error="customPropsError"
        entity-type="glossaryTerm"
        :can-view="customPropsCanView"
        :can-edit="canEditCustomPropertiesCell"
        :on-property-save="onCustomPropertySave"
      />
    </template>
    <template v-else-if="tab.key === 'data_observability'">
      <GenericTab v-if="widgetLayoutFor('data_observability') !== null" :layout="widgetLayoutFor('data_observability') ?? []" page-type="GlossaryTerm">
        <template #widget="{ contentKey, widget }">
          <div v-if="contentKey === DetailWidgetKeys.DESCRIPTION && term" data-testid="widget-description">
            <EntityDescriptionCell
              :remove-blur="isLargeWidget(widget)"
              :description="term.description"
              :entity-name="term.displayName || term.name"
              :has-edit-access="canEditDescription"
              :on-description-update="onDescriptionUpdate"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.RELATED_TERMS && term" data-testid="widget-related-terms">
            <WidgetRelatedTermsCell
              :relations="term.relatedTerms"
              :relation-types="relationTypes"
              :term-options="siblingTermOptions"
              :has-edit-access="canEditGlossaryTermsTerm"
              :on-save="onRelatedTermsSave"
              :on-term-click="openTerm"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.OWNER && term" data-testid="widget-owner">
            <WidgetOwnerCell
              :owners="term.owners"
              :owner-options="catalog?.owners ?? []"
              :has-edit-access="canEditOwnerTerm"
              :on-save="onOwnerSave"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.TAGS && term" data-testid="widget-tags">
            <WidgetTagsCell
              tag-type="Classification"
              :tags="term.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditTags"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.GLOSSARY_TERMS && term" data-testid="widget-glossary-terms">
            <WidgetTagsCell
              tag-type="Glossary"
              :tags="term.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditGlossaryTerms"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.TIER && term" data-testid="widget-tier">
            <WidgetTierCell
              :tags="term.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditTier"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.CERTIFICATION && term" data-testid="widget-certification">
            <WidgetCertificationTagCell
              :tags="term.tags ?? []"
              :options="catalog.tags"
              :has-edit-access="canEditCertification"
              :on-tags-change="onTagsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.WORKFLOW_HISTORY && term" data-testid="widget-workflow-history">
            <WidgetWorkflowHistoryCell
              :glossary-term-fqn="term.fullyQualifiedName"
              :entity-status="term.status"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.SYNONYMS && term" data-testid="widget-synonyms">
            <WidgetSynonymsCell
              :synonyms="term.synonyms"
              :has-edit-access="canEditAllTerm"
              :on-save="onSynonymsSave"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.REFERENCES && term" data-testid="widget-references">
            <WidgetReferencesCell
              :references="term.references"
              :has-edit-access="canEditAllTerm"
              :on-save="onReferencesSave"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.REVIEWER && term" data-testid="widget-reviewer">
            <WidgetReviewerCell
              :reviewers="term.reviewers"
              :options="catalog.owners"
              :has-edit-access="canEditReviewers"
              :on-change="onReviewersChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.DOMAIN && term" data-testid="widget-domain">
            <WidgetDomainCell
              :domains="term.domains"
              :options="catalog.domains"
              :has-edit-access="canEditDomains"
              :on-change="onDomainsChange"
            />
          </div>
          <div v-else-if="contentKey === DetailWidgetKeys.CUSTOM_PROPERTIES && term" data-testid="widget-custom-properties">
            <WidgetCustomPropertiesCell
              :defs="customProperties"
              :values="term.extension ?? {}"
              :error="customPropsError"
              entity-type="glossaryTerm"
              :can-view="customPropsCanView"
              :can-edit="canEditCustomPropertiesCell"
              :on-property-save="onCustomPropertySave"
            />
          </div>
        </template>
      </GenericTab>
      <DataQualityDashboard
        v-if="term"
        is-governance-view
        class-name="data-quality-governance-tab-wrapper"
        :hidden-filters="['glossaryTerms']"
        :initial-filters="termDqInitialFilters"
      />
    </template>
          </Tabs.TabPane>
        </Tabs>
      </template>
      <Alert v-else-if="errorMessage" type="error" show-icon :message="errorMessage" data-testid="entity-detail-error" />
    </Spin>
  <!-- Pin GlossaryTermsV1 renderModals: the asset picker lives at page level. -->
  <AssetSelectionModal
    v-if="term && assetModalVisible"
    type="glossaryTerm"
    :entity-id="term.id"
    :entity-fqn="term.fullyQualifiedName || term.name"
    :open="assetModalVisible"
    :query-filter="assetModalQueryFilter"
    @cancel="assetModalVisible = false"
    @save="handleAssetSave"
  />
  <CustomPropertiesEditModal
    :open="propsOpen"
    :defs="customProperties"
    :values="term?.extension || {}"
    :saving="propsSaving"
    @save="onSaveCustomProperties"
    @cancel="propsOpen = false"
  />
  <FormModal
    :open="editOpen"
    :title="t('terms.editTitle')"
    :ok-text="t('crud.save')"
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
      <Form.Item :label="t('terms.relatedTerms')">
        <Select v-model:value="editForm.relatedTermFqns" mode="multiple" allow-clear>
          <Select.Option
            v-for="item in siblings.filter((candidate) => candidate.id !== term?.id)"
            :key="item.id"
            :value="item.fullyQualifiedName || item.name"
          >
            {{ item.displayName || item.name }}
          </Select.Option>
        </Select>
      </Form.Item>
    </Form>
  </FormModal>
  <RenameDisplayNameModal
    v-if="term && isRenameOpen"
    v-model:open="isRenameOpen"
    :name="term.name"
    :display-name="term.displayName"
    @save="onRenameTerm"
  />
  <EntityStyleModal
    v-if="isStyleOpen"
    v-model:open="isStyleOpen"
    :style="term?.style"
    @save="onSaveTermStyle"
  />
  <ChangeParentHierarchyModal
    v-if="isChangeParentOpen"
    v-model:open="isChangeParentOpen"
    :term="term"
    @moved="onTermMoved"
  />

  <FormModal
    :open="createTermOpen"
    :title="t('governance.glossaries.createTermTitle')"
    :ok-text="t('crud.create')"
    :cancel-text="t('crud.cancel')"
    :confirm-loading="creatingTerm"
    @ok="onCreateChildTerm" @cancel="createTermOpen = false"
  >
    <Form layout="vertical">
      <Form.Item :label="t('crud.name')" required>
        <Input v-model:value="termForm.name" data-testid="create-term-name" />
      </Form.Item>
      <Form.Item :label="t('crud.description')" required>
        <Input.TextArea v-model:value="termForm.description" data-testid="create-term-description" :rows="3" />
      </Form.Item>
      <Form.Item :label="t('crud.displayName')" :extra="t('crud.displayNameHelp')">
        <Input v-model:value="termForm.displayName" />
      </Form.Item>
      <Form.Item :label="t('governance.glossaries.parentTerm')">
        <Select v-model:value="termForm.parent" allow-clear>
          <Select.Option
            v-if="term"
            :key="term.id"
            :value="term.fullyQualifiedName || term.name"
          >
            {{ entityLabel(term) }}
          </Select.Option>
          <Select.Option
            v-for="item in siblings.filter((candidate) => candidate.id !== term?.id)"
            :key="item.id"
            :value="item.fullyQualifiedName || item.name"
          >
            {{ entityLabel(item) }}
          </Select.Option>
        </Select>
      </Form.Item>
      <Form.Item>
        <Checkbox v-model:checked="termForm.mutuallyExclusive">
          {{ t('governance.glossaries.exclusiveHint') }}
        </Checkbox>
      </Form.Item>
    </Form>
  </FormModal>
</div>

</template>

<style scoped>
.glossary-term {
  display: flex;
  flex-direction: column;
  min-height: 0;
  height: 100%;
  overflow: hidden;
}
.glossary-term__header {
  display: flex;
  flex-direction: column;
  align-items: stretch;
  gap: 8px;
  margin-bottom: 8px;
}
.glossary-term__title-row {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: nowrap;
}
.glossary-term__header-actions {
  display: flex;
  flex-shrink: 0;
  align-items: center;
  gap: 16px;
}
.glossary-term__crumb {
  margin-bottom: 4px;
}
.glossary-term__expand-icon--expanded,
.term__expand-icon--expanded {
  transform: rotate(180deg);
}
.glossary-term-tab-label-anchor {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}
.term-assets-tab-wrap {
  display: flex;
  gap: 16px;
  min-height: 0;
}
.term-assets-tab-list {
  flex: 1 1 auto;
  min-width: 0;
}
.term-assets-tab-preview {
  flex: 0 0 320px;
  min-width: 0;
}
</style>
