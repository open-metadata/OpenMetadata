<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue';
import { useI18n } from 'vue-i18n';
import { useRouter } from 'vue-router';
import {Alert, Button, Checkbox, Collapse, Empty, Form, Input, Select, Space, Spin, Table, Tag, Tabs, Typography, message} from 'ant-design-vue';
import SmIcon from '@/components/shared/SmIcon.vue';
import SmBreadcrumb from '@/components/shared/SmBreadcrumb.vue';
import PageHeader from '@/components/shared/PageHeader.vue';
import SmRichTextEditor from '@/components/shared/SmRichTextEditor.vue';
import EntityDescriptionCell from '@/components/shared/EntityDescriptionCell.vue';
import WidgetCertificationTagCell from '@/components/shared/widgets/WidgetCertificationTagCell.vue';
import WidgetDomainCell from '@/components/shared/widgets/WidgetDomainCell.vue';
import WidgetOwnersCell from '@/components/shared/widgets/WidgetOwnersCell.vue';
import WidgetReviewerCell from '@/components/shared/widgets/WidgetReviewerCell.vue';
import WidgetTagsCell from '@/components/shared/widgets/WidgetTagsCell.vue';
import WidgetTierCell from '@/components/shared/widgets/WidgetTierCell.vue';
import { useEntityPermissions } from '@/composables/useEntityPermissions';
import { usePermissionStore } from '@/stores/permissions';
import ActivityFeedTab from '@/features/activity/ActivityFeedTab.vue';
import FormModal from '@/components/shared/FormModal.vue';
import { createGlossary, deleteGlossary, exportGlossaryInCSVFormat, getGlossary, listGlossaries, patchGlossary, updateGlossary } from '@/api/glossaries';
import { setFieldPatch } from '@/admin/jsonPatch';
import GovernanceManageMenu, { type GovernanceManageMenuItem } from '@/components/governance/GovernanceManageMenu.vue';
import ImportOntologyModal from '@/components/governance/ImportOntologyModal.vue';
import RenameDisplayNameModal from '@/components/governance/RenameDisplayNameModal.vue';
import { markCsvJobOwned } from '@/api/csvJobs';
import { latestGovernanceVersionPath } from '@/api/governanceVersions';
import { getGlossaryVersionPath } from '@/catalog/versionPaths';
import { listEntityActivity } from '@/api/activity';
import { listConversations } from '@/api/conversations';
import { getTaskCounts, listTasks } from '@/api/tasks';
import { toEntityLink } from '@/quality/entityLink';
import type { ActivityEvent, CollaborationTask, Conversation } from '@/types/collaboration';
import { confirmDelete } from '@/features/crud/confirmDelete';
import { createGlossaryTerm, listGlossaryTerms, updateGlossaryTerm } from '@/api/glossaryTerms';
import { fetchGlossaryGraphData } from '@/features/ontology/glossaryGraph';
import type { OntologyGraphData } from '@/features/ontology/ontologyGraph';
import OntologyGraphCanvas from '@/features/ontology/OntologyGraphCanvas.vue';
import { governanceTabsFor } from '@/catalog/governanceTabs';
import { GLOSSARY_TAB_ALIASES, GlossaryTabs } from '@/composables/glossaryTabs';
import { useOfficialGlossaryTab } from '@/composables/useOfficialGlossaryTab';
import { DetailWidgetKeys } from '@/catalog/detailWidgetDispatch';
import GenericTab from '@/components/customize/GenericTab.vue';
import { resolveWidgetLayout, isLargeWidget } from '@/composables/customizeWidgetLayout';
import { findCustomizedTabEntry, getDetailsTabWithNewLabel, useCustomPages } from '@/composables/useCustomPages';
import { isUnconditionalMountTab, isWidgetLayoutTab } from '@/views/admin/persona/editors/customizePageData';
import type { WidgetConfig } from '@/views/admin/persona/editors/customizeTypes';
import GlossaryTermsWidget from '@/components/lists/GlossaryTermsWidget.vue';
import type { TermTreeNode } from '@/catalog/glossaryTermTree';
import { entityLabel } from '@/features/crud/paging';
import {
  domainsPatch,
  entityRefsPatch,
  ownersPatch,
  tagsPatch,
  type TagLabelInput,
} from '@/governance/assetPatch';
import { loadGovernanceCatalog, type GovernanceCatalog } from '@/governance/catalogOptions';
import type { EntityRef, TagRef } from '@/types/api';
import type { Glossary, GlossaryTerm } from '@/types/governance';

const props = defineProps<{ id?: string; embedded?: boolean }>();
const { t } = useI18n();
const router = useRouter();

const listLoading = ref(false);
const detailLoading = ref(false);
const listError = ref('');
const detailError = ref('');
const residualNotes = ref<string[]>([]);

const glossaries = ref<Glossary[]>([]);
const glossary = ref<Glossary | null>(null);
const terms = ref<GlossaryTerm[]>([]);
const { activeTab } = useOfficialGlossaryTab(GlossaryTabs.TERMS, GLOSSARY_TAB_ALIASES);

function isActivityTab(key: string): boolean {
  return key === GlossaryTabs.ACTIVITY_FEED || key === 'activity';
}
function isRelationsTab(key: string): boolean {
  return key === GlossaryTabs.RELATIONS_GRAPH || key === 'relations';
}
function isReviewTab(key: string): boolean {
  return key === GlossaryTabs.REVIEW;
}

/**
 * D-4: the composable fetches the glossary's permissions by FQN and
 * derives the flags (deleted-gated). A fetch failure is toasted once
 * via the error watcher; the flags stay all-false (fail-closed).
 */
const glossaryPermissions = useEntityPermissions(
  'glossary',
  () => glossary.value?.fullyQualifiedName || glossary.value?.name || '',
  { deleted: () => glossary.value?.deleted === true },
);
const canEditDescription = computed(() => glossaryPermissions.canEditDescription.value);
const permissionStore = usePermissionStore();
/**
 * D-4 header gates (pin DataAssetsHeader: the edit affordance opens the
 * displayName/description modal, so it is the OR of those field flags;
 * delete is the soft-delete action, so it additionally requires
 * !deleted). The P1 admin line ORs in on top of both.
 */
const canEditGlossary = computed(
  () =>
    permissionStore.isAdminUser ||
    glossaryPermissions.canEditDescription.value ||
    glossaryPermissions.canEditDisplayName.value,
);
const canDeleteGlossary = computed(
  () =>
    glossary.value?.deleted !== true &&
    (permissionStore.isAdminUser || glossaryPermissions.canDelete.value),
);

/**
 * D-2 batch 2 widget-cell gates (P1 dual line): each action gate ORs
 * `isAdminUser` with the derived flag — never only one. The composable
 * exposes only the named flags it owns; the rest go through its generic
 * `can(op)` escape hatch, which applies the same prioritization and
 * deleted gating.
 */
const catalog = ref<GovernanceCatalog>({ owners: [], tags: [], domains: [] });
const canEditTags = computed(() => permissionStore.isAdminUser || glossaryPermissions.can('EditTags'));
const canEditGlossaryTerms = computed(
  () => permissionStore.isAdminUser || glossaryPermissions.can('EditGlossaryTerms'),
);
const canEditOwners = computed(() => permissionStore.isAdminUser || glossaryPermissions.can('EditOwners'));
const canEditDomains = computed(() => permissionStore.isAdminUser || glossaryPermissions.can('EditDomains'));
const canEditTier = computed(() => permissionStore.isAdminUser || glossaryPermissions.can('EditTier'));
const canEditReviewers = computed(
  () => permissionStore.isAdminUser || glossaryPermissions.can('EditReviewers'),
);
const canEditCertification = computed(
  () => permissionStore.isAdminUser || glossaryPermissions.can('EditCertification'),
);

/**
 * B2-G6 glossary CSV export gate (pin GlossaryHeader.component.tsx:564-580
 * `importExportPermissions`): global All/EditAll on GLOSSARY_TERM, or
 * entity All/EditAll on the glossary. The product permission model
 * carries no `All` operation — a user with pin's All has every operation
 * allowed, hence EditAll — so the entity EditAll flag covers both
 * branches; the server enforces the export endpoint regardless.
 */
const canExportGlossary = computed(
  () => permissionStore.isAdminUser || glossaryPermissions.canEditAll.value,
);
const canRenameGlossary = computed(
  () => permissionStore.isAdminUser || glossaryPermissions.canEditDisplayName.value,
);
const isExporting = ref(false);
const isRenameOpen = ref(false);
const isOntologyImportOpen = ref(false);

/**
 * B2-G6 official handleGlossaryExportClick (pin GlossaryHeader): async
 * export of the glossary's terms, then claim the job for the CSV jobs
 * tray so it surfaces even if it finishes before the tray's first fetch
 * (same contract as MetricsListView.onExport). The export button is
 * disabled while an export is in flight; a failure toasts.
 */
async function onExportGlossary(): Promise<void> {
  if (isExporting.value || !glossary.value) {
    return;
  }
  isExporting.value = true;
  try {
    const fqn = glossary.value.fullyQualifiedName || glossary.value.name;
    const job = await exportGlossaryInCSVFormat(fqn);
    markCsvJobOwned(job.jobId);
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('crud.loadFailed'));
  } finally {
    isExporting.value = false;
  }
}

function onImportGlossary(): void {
  if (!glossary.value) {
    return;
  }
  const fqn = glossary.value.fullyQualifiedName || glossary.value.name;
  void router.push({ name: 'bulk-import', params: { entityType: 'glossary', fqn } });
}

async function onRenameGlossary(payload: { name: string; displayName: string }): Promise<void> {
  if (!glossary.value) {
    return;
  }
  const previous = glossary.value.displayName;
  glossary.value = { ...glossary.value, displayName: payload.displayName };
  try {
    await patchGlossary(
      glossary.value.id,
      setFieldPatch('/displayName', previous, payload.displayName),
    );
  } catch (error) {
    glossary.value = { ...glossary.value, displayName: previous };
    message.error(error instanceof Error ? error.message : t('crud.loadFailed'));
  }
}

const manageMenuItems = computed<GovernanceManageMenuItem[]>(() => {
  if (!glossary.value) {
    return [];
  }
  const items: GovernanceManageMenuItem[] = [];
  if (canExportGlossary.value) {
    items.push(
      {
        key: 'export-button',
        id: 'export-button',
        name: t('label.export'),
        description: t('message.export-entity-help', { entity: t('label.glossary-term-lowercase-plural') }),
        onClick: () => { void onExportGlossary(); },
      },
      {
        key: 'import-button',
        id: 'import-button',
        name: t('label.import'),
        description: t('message.import-entity-help', { entity: t('label.glossary-term-lowercase') }),
        onClick: onImportGlossary,
      },
      {
        key: 'import-ontology-button',
        id: 'import-ontology-button',
        name: t('label.import-ontology'),
        description: t('message.import-ontology-help'),
        onClick: () => { isOntologyImportOpen.value = true; },
      },
    );
  }
  if (canRenameGlossary.value) {
    items.push({
      key: 'rename-button',
      id: 'rename-button',
      name: t('label.rename'),
      description: t('message.rename-entity', { entity: t('label.glossary') }),
      onClick: () => { isRenameOpen.value = true; },
    });
  }
  if (canDeleteGlossary.value) {
    items.push({
      key: 'delete-button',
      id: 'delete-button',
      name: t('label.delete'),
      description: t('message.delete-entity-type-action-description', { entityType: t('label.glossary') }),
      danger: true,
      onClick: () => { void onDeleteGlossary(); },
    });
  }
  return items;
});

watch(
  () => glossaryPermissions.error.value,
  (error) => {
    if (error) {
      message.error(error instanceof Error ? error.message : t('crud.loadFailed'));
    }
  },
);

// Activity feed + tasks (A3, official GlossaryDetails ActivityFeedTab):
// activity events via listEntityActivity('glossary', fqn), conversations
// via listConversations(entityLink), tasks via listTasks(aboutEntity).
// Each source fails independently (a tasks failure must not blank the
// feed), mirroring the domain/detail precedent of failing soft with an
// honest error note. Loaded lazily on first activity-tab activation per
// glossary, never eagerly on the terms tab.
const activityEvents = ref<ActivityEvent[]>([]);
const activityConversations = ref<Conversation[]>([]);
const activityError = ref('');
const activityLoadedFor = ref('');
const activityLoading = ref(false);
const reviewTasks = ref<CollaborationTask[]>([]);
const reviewCount = ref(0);
const reviewError = ref('');
const reviewLoadedFor = ref('');
const reviewLoading = ref(false);

async function loadReview(): Promise<void> {
  const current = glossary.value;
  const fqn = current?.fullyQualifiedName || current?.name;
  if (!fqn || reviewLoadedFor.value === current?.id || reviewLoading.value) {
    return;
  }
  reviewLoading.value = true;
  reviewError.value = '';
  try {
    const aboutEntity = toEntityLink('glossary', fqn);
    const [taskPage, counts] = await Promise.all([
      listTasks({ aboutEntity, limit: 20 }).catch(() => ({ data: [] as CollaborationTask[] })),
      getTaskCounts({ aboutEntity }).catch(() => ({ open: 0 })),
    ]);
    reviewTasks.value = taskPage.data;
    reviewCount.value = counts.open ?? taskPage.data.length;
    reviewLoadedFor.value = current?.id ?? '';
  } catch (error) {
    reviewError.value = error instanceof Error ? error.message : t('crud.loadFailed');
  } finally {
    reviewLoading.value = false;
  }
}

async function loadActivity(): Promise<void> {
  const current = glossary.value;
  const fqn = current?.fullyQualifiedName || current?.name;
  if (!fqn || activityLoadedFor.value === current?.id || activityLoading.value) {
    return;
  }
  activityLoading.value = true;
  activityError.value = '';
  try {
    const [activityPage, conversationPage] = await Promise.all([
      listEntityActivity('glossary', fqn).catch(() => ({ data: [] as ActivityEvent[] })),
      listConversations({ entityLink: toEntityLink('glossary', fqn), limit: 20 }).catch(
        () => ({ data: [] as Conversation[] }),
      ),
    ]);
    activityEvents.value = activityPage.data;
    activityConversations.value = conversationPage.data;
    activityLoadedFor.value = current?.id ?? '';
  } catch (error) {
    activityError.value = error instanceof Error ? error.message : t('crud.loadFailed');
  } finally {
    activityLoading.value = false;
  }
}

watch(activeTab, (tab) => {
  if (isActivityTab(tab)) {
    void loadActivity();
  }
  if (isReviewTab(tab)) {
    void loadReview();
  }
  if (isRelationsTab(tab)) {
    void loadRelations();
  }
});

// Relations graph (M-Next A3, official OntologyExplorer scope=glossary):
// a read-only G6 canvas over the glossary's own terms (parentOf edges +
// typed relatedTerms edges), fetched lazily on first relations-tab
// activation per glossary, never eagerly on the terms tab. canEdit is
// false: the canvas never emits a relation here.
const relationsGraph = ref<OntologyGraphData | null>(null);
const relationsLoading = ref(false);
const relationsError = ref('');
const relationsLoadedFor = ref('');

async function loadRelations(): Promise<void> {
  const current = glossary.value;
  if (!current?.id || relationsLoadedFor.value === current.id || relationsLoading.value) {
    return;
  }
  relationsLoading.value = true;
  relationsError.value = '';
  try {
    relationsGraph.value = await fetchGlossaryGraphData(current.id);
    relationsLoadedFor.value = current.id;
  } catch (error) {
    relationsGraph.value = null;
    relationsError.value = error instanceof Error ? error.message : t('crud.loadFailed');
  } finally {
    relationsLoading.value = false;
  }
}
const editOpen = ref(false);
const editKey = ref(0);
const descriptionEditorRef = ref<{ getEditorContent: () => string } | null>(null);
const createGlossaryOpen = ref(false);
const createTermOpen = ref(false);
const saving = ref(false);
const creatingGlossary = ref(false);
const creatingTerm = ref(false);
// D-2 batch 4: the terms tables (default pane + widget cell) are the
// GlossaryTermsWidget, which self-fetches; the view only keeps the
// `terms` list for the create/edit parent picker and the term-count
// fallback. `termsRefreshKey` forces the widget to reload after a
// term is created or edited; `editingTerm` turns the create modal
// into edit mode (updateGlossaryTerm PUT, name read-only).
const termsRefreshKey = ref(0);
const editingTerm = ref<TermTreeNode | null>(null);

const editForm = reactive({
  displayName: '',
  description: '',
  mutuallyExclusive: false,
});
const glossaryForm = reactive({
  name: '',
  displayName: '',
  description: '',
  mutuallyExclusive: false,
});
const termForm = reactive({
  name: '',
  displayName: '',
  description: '',
  parent: undefined as string | undefined,
  mutuallyExclusive: false,
});

const activeId = computed(() => props.id || glossary.value?.id || '');

/** Glossary tabs are data from the Stage 4 governance registry; the terms
 *  label keeps its live count, and the activity label counts the items
 *  actually rendered in the activity pane (events + conversations +
 *  tasks) once loaded — never a hard-coded 0. The relations pane stays
 *  an honest residual (see the A3 note below). */
const activityCount = computed(
  () => activityEvents.value.length + activityConversations.value.length,
);
// C-4 consume side: the selected persona's Glossary page replaces
// these tabs (official `getDetailsTabWithNewLabel` — see
// `useCustomPages.ts`). No tab is preserved: every rendered key
// resolves to an official Glossary id, exactly (`terms`) or through
// an alias (`relations_graph` → `relations`, `activity_feed` →
// `activity`), so a customization can remove any of them.
const { customizedPage } = useCustomPages('Glossary');

const glossaryTabs = computed(() =>
  getDetailsTabWithNewLabel(
    governanceTabsFor('glossary').map((tab) => ({
      ...tab,
      label:
        tab.key === 'terms'
          ? termCountLabel.value
          : isActivityTab(tab.key)
            ? t(tab.labelKey, { count: activityCount.value })
            : isReviewTab(tab.key)
              ? t(tab.labelKey, { count: reviewCount.value })
              : t(tab.labelKey),
    })),
    customizedPage.value?.tabs,
  ),
);

// Widget layer (B-8, batch 6 mount-gate convergence): the widget grid
// mounts on this page type's widget-layout tab (Glossary: terms) —
// with the default layout when no customized page exists (the
// official getLayoutFromCustomizedPage default branch), because the
// terms tab is an unconditional-mount tab (`isUnconditionalMountTab`,
// verified against pin: the terms default layout's widgets are all
// dispatched by this view's chain and the default panel's content —
// description + terms table — is covered by the grid). When a
// customized page exists, the grid renders the entry's resolved
// layout. Other tabs keep their existing panels: the unconditional
// branch fires only for the mount slot key, so a missing entry on a
// non-mount tab still yields null (and the editor saves ALL tabs with
// layout: [] on the non-mount ones, so entry resolution alone would
// blank every other tab). The entry's own id — never the rendered
// key — is passed to the layout resolver, because the official lookup
// matches tab entries by id only (`customizeWidgetLayout.ts`). The
// rail aside stays visible in both modes: it is page chrome, not tab
// content, so a DOMAIN/OWNERS/REVIEWER/TAGS widget duplicates the
// rail entry it mirrors.
// Dispatch-resolvable keys with no branch in this view's widget chain,
// absent on purpose, so their cells stay empty (same disclosure format
// as AssetDetailView): DATA_PRODUCTS — the Glossary spec carries it,
// but GLOSSARY_FIELDS does not request it and the Glossary type carries
// none, so there is no supporting data; EXPERTS — the Glossary spec
// (`entity/data/glossary.json`) carries no such field; CUSTOM_PROPERTIES
// — this view loads no custom-property defs and the Glossary type
// carries no `extension`, so the widget would need a defs fetch (see
// the defs-fetch pattern in DomainDetailView); KNOWLEDGE_ARTICLE — no
// knowledge-article data source exists in the product. LEFT_PANEL is
// structural, not a missing branch: GenericTab renders the panel's
// children and never offers the panel itself to the slot.
function widgetLayoutFor(tabKey: string): WidgetConfig[] | null {
  const entry = findCustomizedTabEntry(customizedPage.value?.tabs, tabKey);
  // Batch 6 mount-gate convergence: the official tab id for this slot
  // (the entry's id when customized, the mount tab id otherwise).
  const tabId = entry?.id ?? 'terms';
  // A flipped mount tab mounts the grid with the default layout when
  // no customized entry exists (official getLayoutFromCustomizedPage
  // default branch); an unflipped tab keeps the legacy default pane.
  // Only the mount slot may take the unconditional branch — this
  // function also gates the non-mount tabs in the per-tab loop, and
  // without the slot check every tab would mount the mount tab's
  // default grid when no entry exists.
  if (!entry && (tabKey !== 'terms' || !isUnconditionalMountTab('Glossary', tabId))) {
    return null;
  }
  if (entry && (!entry.id || !isWidgetLayoutTab('Glossary', entry.id))) {
    return null;
  }
  return resolveWidgetLayout('Glossary', tabId, customizedPage.value);
}

const termCountLabel = computed(() => {
  const n = glossary.value?.termCount ?? terms.value.length;
  return t('governance.glossaries.termsTabCount', { count: n });
});

// B-1 clamp (official `getRenderedActiveTab`): the native Tabs below
// is v-model-bound to `activeTab`, so unlike the shell consumers the
// state itself must follow the rendered list — a customization that
// removes the current tab (e.g. `terms`) would otherwise leave no
// selected tab and a blank content area. The clamp runs immediately
// (the persona document may already be loaded at mount) and on every
// tab-list change; it sits here, after `termCountLabel`, because the
// immediate run evaluates `glossaryTabs`, which reads that label.
// Assigning `activeTab` fires the lazy-load watcher above when the
// clamped-to tab is `activity`/`relations`: that fetch is the visible
// tab's own lazy load, not a duplicate — both loaders are guarded by
// their loaded-for/loading flags, and `loadDetail` re-checks
// `activeTab` after the glossary arrives, so a clamp that lands
// before the detail load still loads exactly once. An empty list
// clamps to `''` and the `v-if` on Tabs keeps it unmounted, the
// shell's empty-list guard semantics.
watch(
  glossaryTabs,
  (tabs) => {
    if (!tabs.some((tab) => tab.key === activeTab.value)) {
      activeTab.value = tabs[0]?.key ?? '';
    }
  },
  { immediate: true },
);

function refLabel(ref: EntityRef): string {
  return ref.displayName || ref.name || ref.fullyQualifiedName || '—';
}

function tagLabel(tag: TagRef): string {
  return tag.name || tag.tagFQN;
}

async function loadGlossaryList(): Promise<void> {
  listLoading.value = true;
  listError.value = '';
  try {
    const page = await listGlossaries({ limit: 100 });
    glossaries.value = page.data;
  } catch (error) {
    glossaries.value = [];
    listError.value = error instanceof Error ? error.message : t('crud.loadFailed');
  } finally {
    listLoading.value = false;
  }
}

async function loadDetail(id: string): Promise<void> {
  detailLoading.value = true;
  detailError.value = '';
  residualNotes.value = [];
  activityEvents.value = [];
  activityConversations.value = [];
  activityError.value = '';
  activityLoadedFor.value = '';
  relationsGraph.value = null;
  relationsError.value = '';
  relationsLoadedFor.value = '';
  try {
    glossary.value = await getGlossary(id);
    try {
      const page = await listGlossaryTerms({ glossary: id, limit: 100 });
      terms.value = page.data;
    } catch (error) {
      terms.value = [];
      residualNotes.value.push('governance.glossaries.residualTerms');
      if (!detailError.value) {
        detailError.value = error instanceof Error ? error.message : t('crud.loadFailed');
      }
    }
    if (isActivityTab(activeTab.value) || isReviewTab(activeTab.value)) {
      await loadActivity();
    }
    if (isReviewTab(activeTab.value)) {
      await loadReview();
    }
    if (isRelationsTab(activeTab.value)) {
      await loadRelations();
    }
  } catch (error) {
    glossary.value = null;
    terms.value = [];
    detailError.value = error instanceof Error ? error.message : t('crud.loadFailed');
  } finally {
    detailLoading.value = false;
  }
}

async function ensureSelection(): Promise<void> {
  await loadGlossaryList();
  if (props.id) {
    await loadDetail(props.id);
    return;
  }
  const first = glossaries.value[0];
  if (first?.id) {
    await router.replace({ name: 'governance-glossary', params: { id: first.id } });
    return;
  }
  glossary.value = null;
  terms.value = [];
}

function selectGlossary(item: Glossary): void {
  if (!item.id || item.id === props.id) {
    return;
  }
  void router.push({ name: 'governance-glossary', params: { id: item.id } });
}

async function copyFqn(): Promise<void> {
  const fqn = glossary.value?.fullyQualifiedName || glossary.value?.name;
  if (!fqn || !navigator.clipboard?.writeText) {
    message.info(t('governance.glossaries.copyUnavailable'));
    return;
  }
  try {
    await navigator.clipboard.writeText(fqn);
    message.success(t('governance.glossaries.copied'));
  } catch {
    message.info(t('governance.glossaries.copyUnavailable'));
  }
}

async function onDeleteGlossary(): Promise<void> {
  if (!glossary.value) {
    return;
  }
  const confirmed = await confirmDelete({
    title: t('crud.deleteTitle'),
    content: t('crud.deleteConfirm', { name: entityLabel(glossary.value) }),
    okText: t('crud.delete'),
    cancelText: t('crud.cancel'),
  });
  if (!confirmed) {
    return;
  }
  try {
    await deleteGlossary(glossary.value.id, { hardDelete: true, recursive: true });
    message.success(t('crud.deletedName', { name: entityLabel(glossary.value) }));
    await router.push({ name: 'governance-glossaries' });
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('crud.deleteFailed'));
  }
}

async function onOpenVersions(): Promise<void> {
  const targetId = glossary.value?.id ?? props.id;
  if (!targetId) {
    return;
  }
  try {
    const path = await latestGovernanceVersionPath('glossary', targetId, (version) => getGlossaryVersionPath(targetId, version));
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
  if (!glossary.value) {
    return;
  }
  editForm.displayName = glossary.value.displayName || '';
  editForm.description = glossary.value.description || '';
  editForm.mutuallyExclusive = Boolean(glossary.value.mutuallyExclusive);
  // Rebuild the rich-text editor so it opens on the current description.
  editKey.value += 1;
  editOpen.value = true;
}

async function onSave(): Promise<void> {
  if (!glossary.value) {
    return;
  }
  saving.value = true;
  try {
    await updateGlossary({
      name: glossary.value.name,
      description: descriptionEditorRef.value?.getEditorContent()?.trim() ?? editForm.description.trim(),
      displayName: editForm.displayName.trim() || undefined,
      mutuallyExclusive: editForm.mutuallyExclusive,
    });
    editOpen.value = false;
    message.success(t('governance.glossaries.updated'));
    await loadDetail(glossary.value.id);
    await loadGlossaryList();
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
  if (!glossary.value) {
    return;
  }
  await updateGlossary({
    name: glossary.value.name,
    description,
    displayName: glossary.value.displayName || undefined,
    mutuallyExclusive: Boolean(glossary.value.mutuallyExclusive),
  });
  message.success(t('governance.glossaries.updated'));
  await loadDetail(glossary.value.id);
  await loadGlossaryList();
}

/**
 * D-2 batch 2 widget-cell saves: each is one field's JSON Patch
 * (governance saves go through PATCH, not the full PUT — the
 * CreateGlossaryRequest body does not carry these fields, so a PUT
 * would drop them). Each throws on failure so the cell keeps its
 * editor open.
 */
async function reloadGlossary(): Promise<void> {
  if (!glossary.value) {
    return;
  }
  await loadDetail(glossary.value.id);
  await loadGlossaryList();
}

async function onTagsChange(tags: TagLabelInput[]): Promise<void> {
  if (!glossary.value) {
    return;
  }
  await patchGlossary(glossary.value.id, tagsPatch(glossary.value.tags, tags));
  message.success(t('governance.glossaries.updated'));
  await reloadGlossary();
}

async function onOwnersChange(owners: Array<{ id: string; type: 'user' | 'team' }>): Promise<void> {
  if (!glossary.value) {
    return;
  }
  await patchGlossary(glossary.value.id, ownersPatch(glossary.value.owners, owners));
  message.success(t('governance.glossaries.updated'));
  await reloadGlossary();
}

async function onReviewersChange(reviewers: Array<{ id: string; type: 'user' | 'team' }>): Promise<void> {
  if (!glossary.value) {
    return;
  }
  await patchGlossary(glossary.value.id, entityRefsPatch('/reviewers', glossary.value.reviewers, reviewers));
  message.success(t('governance.glossaries.updated'));
  await reloadGlossary();
}

async function onDomainsChange(domainIds: string[]): Promise<void> {
  if (!glossary.value) {
    return;
  }
  await patchGlossary(glossary.value.id, domainsPatch(glossary.value.domains, domainIds));
  message.success(t('governance.glossaries.updated'));
  await reloadGlossary();
}

async function onCreateGlossary(): Promise<void> {
  creatingGlossary.value = true;
  try {
    const created = await createGlossary({
      name: glossaryForm.name.trim(),
      description: glossaryForm.description.trim(),
      displayName: glossaryForm.displayName.trim() || undefined,
      mutuallyExclusive: glossaryForm.mutuallyExclusive,
    });
    createGlossaryOpen.value = false;
    glossaryForm.name = '';
    glossaryForm.displayName = '';
    glossaryForm.description = '';
    glossaryForm.mutuallyExclusive = false;
    message.success(t('governance.glossaries.created', { name: created.name }));
    await loadGlossaryList();
    if (created.id) {
      await router.push({ name: 'governance-glossary', params: { id: created.id } });
    }
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('crud.createFailed'));
  } finally {
    creatingGlossary.value = false;
  }
}

async function onCreateTerm(): Promise<void> {
  if (!glossary.value) {
    return;
  }
  creatingTerm.value = true;
  try {
    if (editingTerm.value) {
      // Edit mode (D-2 batch 4): the term name is the key and is not
      // editable; the full PUT body carries the edited fields.
      await updateGlossaryTerm({
        glossary: glossary.value.fullyQualifiedName || glossary.value.name,
        name: editingTerm.value.name,
        description: termForm.description.trim(),
        displayName: termForm.displayName.trim() || undefined,
        parent: termForm.parent,
        mutuallyExclusive: termForm.mutuallyExclusive,
      });
      createTermOpen.value = false;
      editingTerm.value = null;
      resetTermForm();
      message.success(t('terms.updated'));
    } else {
      const created = await createGlossaryTerm({
        glossary: glossary.value.fullyQualifiedName || glossary.value.name,
        name: termForm.name.trim(),
        description: termForm.description.trim(),
        displayName: termForm.displayName.trim() || undefined,
        parent: termForm.parent,
        mutuallyExclusive: termForm.mutuallyExclusive,
      });
      createTermOpen.value = false;
      resetTermForm();
      message.success(t('governance.glossaries.termCreated', { name: created.name }));
    }
    await loadDetail(glossary.value.id);
    await loadGlossaryList();
    termsRefreshKey.value += 1;
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('governance.glossaries.termCreateFailed'));
  } finally {
    creatingTerm.value = false;
  }
}

function resetTermForm(): void {
  termForm.name = '';
  termForm.displayName = '';
  termForm.description = '';
  termForm.parent = undefined;
  termForm.mutuallyExclusive = false;
}

/** Widget add-term: open the create modal, prefilled with the parent when the row action asked for a child term. */
function openCreateTerm(parent?: TermTreeNode): void {
  editingTerm.value = null;
  resetTermForm();
  termForm.parent = parent?.fullyQualifiedName;
  createTermOpen.value = true;
}

/** Widget edit-term: reuse the create modal in edit mode (name read-only). */
function openEditTerm(term: TermTreeNode): void {
  editingTerm.value = term;
  termForm.name = term.name;
  termForm.displayName = term.displayName ?? '';
  termForm.description = term.description ?? '';
  termForm.parent = term.parent?.fullyQualifiedName;
  termForm.mutuallyExclusive = term.mutuallyExclusive ?? false;
  createTermOpen.value = true;
}

function onRailAdd(kind: string): void {
  message.info(t('governance.glossaries.railAddResidual', { kind }));
}

watch(
  () => props.id,
  (id) => {
    if (id) {
      void loadDetail(id);
      if (!glossaries.value.length) {
        void loadGlossaryList();
      }
    } else {
      void ensureSelection();
    }
  },
);

onMounted(() => {
  void ensureSelection();
  void loadGovernanceCatalog()
    .then((loaded) => {
      catalog.value = loaded;
    })
    .catch(() => undefined);
});
</script>

<template>
  <div class="glossary" :class="{ 'glossary--embedded': embedded }" data-testid="glossary-workspace">
    <aside v-if="!embedded" class="glossary__pane glossary__pane--list" data-testid="glossary-list-pane">
      <div class="glossary__list-head">
        <Typography.Text strong>{{ t('nav.glossary') }}</Typography.Text>
        <Button
          type="link"
          size="small"
          data-testid="create-glossary"
          @click="createGlossaryOpen = true"
        >
          <template #icon><SmIcon icon-key="action-plus" /></template>
          {{ t('governance.glossaries.add') }}
        </Button>
      </div>
      <Spin :spinning="listLoading">
        <Alert v-if="listError" type="error" show-icon :message="listError" class="glossary__alert" />
        <Empty
          v-else-if="!listLoading && !glossaries.length"
          data-testid="glossary-list-empty"
          :description="t('governance.glossaries.emptyList')"
        />
        <ul v-else class="glossary__list" data-testid="glossary-list">
          <li
            v-for="item in glossaries"
            :key="item.id"
            class="glossary__list-item"
            :class="{ 'glossary__list-item--active': item.id === activeId }"
            :data-testid="`glossary-row-${item.id}`"
            @click="selectGlossary(item)"
          >
            <SmIcon icon-key="action-book" class="glossary__list-icon" />
            <span class="glossary__list-label">{{ entityLabel(item) }}</span>
          </li>
        </ul>
      </Spin>
    </aside>

    <section class="glossary__pane glossary__pane--center" data-testid="glossary-detail-pane">
      <Spin :spinning="detailLoading">
        <Empty
          v-if="!detailLoading && !glossary && !detailError"
          data-testid="glossary-detail-empty"
          :description="t('governance.glossaries.selectOrCreate')"
        />
        <template v-else-if="glossary">
          <div class="glossary__header">
            <div class="glossary__title-block">
              <!-- A19: the hand-written Breadcrumb + level-3 title block
                   converges into the single PageHeader (D5:收敛，不豁免),
                   following the GlossaryTermDetailView precedent. The
                   breadcrumb keeps its testid via SmBreadcrumb; the FQN
                   line (with its copy button) moves into PageHeader's
                   `below` slot, so no title information is lost. -->
              <SmBreadcrumb
                class="glossary__crumb"
                test-id="glossary-breadcrumb"
                :items="[
                  { label: t('nav.glossaries'), routeName: 'governance-glossaries' },
                  { label: entityLabel(glossary) },
                ]"
              />
              <PageHeader :header="entityLabel(glossary)" test-id="glossary-page-header">
                <template #below>
                  <div class="glossary__fqn">
                    <Typography.Text type="secondary" data-testid="glossary-fqn">
                      {{ glossary.fullyQualifiedName || glossary.name }}
                    </Typography.Text>
                    <Button
                      type="text"
                      size="small"
                      data-testid="glossary-copy-fqn"
                      :aria-label="t('governance.glossaries.copyFqn')"
                      @click="copyFqn"
                    >
                      <SmIcon icon-key="action-copy" />
                    </Button>
                  </div>
                </template>
              </PageHeader>
            </div>
            <Space>
              <Button type="primary" data-testid="create-term" @click="openCreateTerm()">
                {{ t('governance.glossaries.addTerm') }}
              </Button>
              <Button data-testid="glossary-versions" @click="onOpenVersions">{{ t('governance.versions.openVersions') }}</Button>
              <GovernanceManageMenu
                :items="manageMenuItems"
                :entity-label="t('label.glossary')"
              />
            </Space>
          </div>

          <Alert
            v-for="note in residualNotes"
            :key="note"
            type="info"
            show-icon
            class="glossary__alert"
            :message="t(note)"
          />
          <Alert v-if="detailError" type="error" show-icon :message="detailError" class="glossary__alert" />

          <Tabs v-if="glossaryTabs.length" v-model:active-key="activeTab" data-testid="glossary-tabs">
            <Tabs.TabPane
              v-for="tab in glossaryTabs"
              :key="tab.key"
              :tab="tab.label"
              :data-testid="`glossary-tab-${tab.key}`"
            >
              <GenericTab v-if="widgetLayoutFor(tab.key) !== null" :layout="widgetLayoutFor(tab.key) ?? []" page-type="Glossary">
                <template #widget="{ contentKey, widget }">
                  <div v-if="contentKey === DetailWidgetKeys.DESCRIPTION && glossary" data-testid="widget-description">
                    <EntityDescriptionCell
                      :description="glossary.description"
                      :entity-name="glossary.displayName || glossary.name"
                      :has-edit-access="canEditDescription"
                      :expanded="(glossary.termCount ?? terms.length) === 0"
                      :remove-blur="isLargeWidget(widget)"
                      :empty-text="t('governance.glossaries.noDescription')"
                      :on-description-update="onDescriptionUpdate"
                    />
                  </div>
                  <div v-else-if="contentKey === DetailWidgetKeys.TERMS_TABLE && glossary" data-testid="widget-terms-table">
                    <GlossaryTermsWidget
                      :glossary="glossary"
                      :deleted="glossary.deleted === true"
                      :refresh-key="termsRefreshKey"
                      @add-term="openCreateTerm"
                      @edit-term="openEditTerm"
                    />
                  </div>
                  <div v-else-if="contentKey === DetailWidgetKeys.DOMAIN && glossary" data-testid="widget-domain">
                    <Typography.Text strong>{{ t('governance.glossaries.railDomain') }}</Typography.Text>
                    <WidgetDomainCell
                      :domains="glossary.domains"
                      :options="catalog.domains"
                      :has-edit-access="canEditDomains"
                      :on-change="onDomainsChange"
                    />
                  </div>
                  <div v-else-if="contentKey === DetailWidgetKeys.OWNERS && glossary" data-testid="widget-owners">
                    <Typography.Text strong>{{ t('governance.glossaries.railOwners') }}</Typography.Text>
                    <WidgetOwnersCell
                      :owners="glossary.owners"
                      :options="catalog.owners"
                      :has-edit-access="canEditOwners"
                      :on-change="onOwnersChange"
                    />
                  </div>
                  <div v-else-if="contentKey === DetailWidgetKeys.REVIEWER && glossary" data-testid="widget-reviewer">
                    <Typography.Text strong>{{ t('governance.glossaries.railReviewers') }}</Typography.Text>
                    <WidgetReviewerCell
                      :reviewers="glossary.reviewers"
                      :options="catalog.owners"
                      :has-edit-access="canEditReviewers"
                      :on-change="onReviewersChange"
                    />
                  </div>
                  <div v-else-if="contentKey === DetailWidgetKeys.TAGS && glossary" data-testid="widget-tags">
                    <Typography.Text strong>{{ t('governance.glossaries.railTags') }}</Typography.Text>
                    <WidgetTagsCell
                      tag-type="Classification"
                      :tags="glossary.tags ?? []"
                      :options="catalog.tags"
                      :has-edit-access="canEditTags"
                      :on-tags-change="onTagsChange"
                    />
                  </div>
                  <div v-else-if="contentKey === DetailWidgetKeys.GLOSSARY_TERMS && glossary" data-testid="widget-glossary-terms">
                    <Typography.Text strong>{{ t('asset.tabs.glossaryTerms') }}</Typography.Text>
                    <WidgetTagsCell
                      tag-type="Glossary"
                      :tags="glossary.tags ?? []"
                      :options="catalog.tags"
                      :has-edit-access="canEditGlossaryTerms"
                      :on-tags-change="onTagsChange"
                    />
                  </div>
                  <div v-else-if="contentKey === DetailWidgetKeys.TIER && glossary" data-testid="widget-tier">
                    <Typography.Text strong>{{ t('label.tier') }}</Typography.Text>
                    <WidgetTierCell
                      :tags="glossary.tags ?? []"
                      :options="catalog.tags"
                      :has-edit-access="canEditTier"
                      :on-tags-change="onTagsChange"
                    />
                  </div>
                  <div v-else-if="contentKey === DetailWidgetKeys.CERTIFICATION && glossary" data-testid="widget-certification">
                    <Typography.Text strong>{{ t('label.certification') }}</Typography.Text>
                    <WidgetCertificationTagCell
                      :tags="glossary.tags ?? []"
                      :options="catalog.tags"
                      :has-edit-access="canEditCertification"
                      :on-tags-change="onTagsChange"
                    />
                  </div>
                </template>
              </GenericTab>
              <template v-else>
              <template v-if="isRelationsTab(tab.key)">
                <Spin :spinning="relationsLoading" data-testid="glossary-relations-loading">
                  <Alert v-if="relationsError" type="error" show-icon :message="relationsError" />
                  <OntologyGraphCanvas
                    v-else-if="relationsGraph && relationsGraph.nodes.length > 0"
                    :graph="relationsGraph"
                    :can-edit="false"
                  />
                  <Empty
                    v-else-if="!relationsLoading"
                    :description="t('governance.glossaries.relationsEmpty')"
                    data-testid="glossary-relations-empty"
                  />
                </Spin>
              </template>
              <template v-else-if="isReviewTab(tab.key)">
                <Spin :spinning="reviewLoading" data-testid="glossary-review-loading">
                  <Alert v-if="reviewError" type="error" show-icon :message="reviewError" />
                  <Table
                    row-key="id"
                    data-testid="glossary-review-tasks"
                    :columns="[
                      { title: t('crud.name'), dataIndex: 'displayName', key: 'name' },
                      { title: t('governance.glossaries.taskType'), dataIndex: 'type', key: 'type' },
                      { title: t('governance.glossaries.taskStatus'), dataIndex: 'status', key: 'status' },
                    ]"
                    :data-source="
                      reviewTasks.map((task) => ({
                        ...task,
                        displayName: task.displayName || task.name || task.id,
                      }))
                    "
                    :pagination="false"
                    size="small"
                  />
                  <Empty
                    v-if="!reviewLoading && !reviewTasks.length"
                    :description="t('governance.glossaries.tasksEmpty')"
                    data-testid="glossary-review-empty"
                  />
                </Spin>
              </template>
              <template v-else-if="isActivityTab(tab.key)">
                <Spin :spinning="activityLoading" data-testid="glossary-activity-loading">
                  <Alert v-if="activityError" type="error" show-icon :message="activityError" />
                  <ActivityFeedTab
                    :active="isActivityTab(activeTab)"
                    :activity="activityEvents"
                    :conversations="activityConversations"
                    :collaboration-error="''"
                    entity-type="glossary"
                    :fqn="glossary.fullyQualifiedName || glossary.name"
                  />
                </Spin>
              </template>
              </template>
            </Tabs.TabPane>
          </Tabs>
        </template>
        <Alert v-else-if="detailError" type="error" show-icon :message="detailError" />
      </Spin>
    </section>

    <aside class="glossary__pane glossary__pane--rail" data-testid="glossary-rail">
      <Collapse
        ghost
        :bordered="false"
        expand-icon-position="end"
        :default-active-key="['domain', 'owners', 'reviewers', 'tags']"
      >
        <template #expandIcon="{ isActive }">
          <SmIcon v-if="isActive" icon-key="action-chevron-down" />
          <SmIcon v-else icon-key="action-chevron-right" />
        </template>
        <Collapse.Panel key="domain" data-testid="rail-domain">
          <template #header>
            <div class="glossary__rail-head">
              <span>{{ t('governance.glossaries.railDomain') }}</span>
              <Button
                type="text"
                size="small"
                data-testid="rail-domain-add"
                :disabled="!glossary"
                @click.stop="onRailAdd(t('governance.glossaries.railDomain'))"
              >
                <SmIcon icon-key="action-plus" />
              </Button>
            </div>
          </template>
          <Empty
            v-if="!glossary?.domains?.length"
            :image="Empty.PRESENTED_IMAGE_SIMPLE"
            :description="t('governance.glossaries.noDomains')"
          />
          <Space v-else wrap>
            <Tag v-for="domain in glossary.domains" :key="domain.id || domain.name">
              {{ refLabel(domain) }}
            </Tag>
          </Space>
        </Collapse.Panel>
        <Collapse.Panel key="owners" data-testid="rail-owners">
          <template #header>
            <div class="glossary__rail-head">
              <span>{{ t('governance.glossaries.railOwners') }}</span>
              <Button
                type="text"
                size="small"
                data-testid="rail-owners-add"
                :disabled="!glossary"
                @click.stop="onRailAdd(t('governance.glossaries.railOwners'))"
              >
                <SmIcon icon-key="action-plus" />
              </Button>
            </div>
          </template>
          <Empty
            v-if="!glossary?.owners?.length"
            :image="Empty.PRESENTED_IMAGE_SIMPLE"
            :description="t('governance.glossaries.noOwners')"
          />
          <Space v-else wrap>
            <Tag v-for="owner in glossary.owners" :key="owner.id || owner.name">
              {{ refLabel(owner) }}
            </Tag>
          </Space>
        </Collapse.Panel>
        <Collapse.Panel key="reviewers" data-testid="rail-reviewers">
          <template #header>
            <div class="glossary__rail-head">
              <span>{{ t('governance.glossaries.railReviewers') }}</span>
              <Button
                type="text"
                size="small"
                data-testid="rail-reviewers-add"
                :disabled="!glossary"
                @click.stop="onRailAdd(t('governance.glossaries.railReviewers'))"
              >
                <SmIcon icon-key="action-plus" />
              </Button>
            </div>
          </template>
          <Empty
            v-if="!glossary?.reviewers?.length"
            :image="Empty.PRESENTED_IMAGE_SIMPLE"
            :description="t('governance.glossaries.noReviewers')"
          />
          <Space v-else wrap>
            <Tag v-for="reviewer in glossary.reviewers" :key="reviewer.id || reviewer.name">
              {{ refLabel(reviewer) }}
            </Tag>
          </Space>
        </Collapse.Panel>
        <Collapse.Panel key="tags" data-testid="rail-tags">
          <template #header>
            <div class="glossary__rail-head">
              <span>{{ t('governance.glossaries.railTags') }}</span>
              <Button
                type="text"
                size="small"
                data-testid="rail-tags-add"
                :disabled="!glossary"
                @click.stop="onRailAdd(t('governance.glossaries.railTags'))"
              >
                <SmIcon icon-key="action-plus" />
              </Button>
            </div>
          </template>
          <Empty
            v-if="!glossary?.tags?.length"
            :image="Empty.PRESENTED_IMAGE_SIMPLE"
            :description="t('governance.glossaries.noTags')"
          />
          <Space v-else wrap>
            <Tag v-for="tag in glossary.tags" :key="tag.tagFQN">{{ tagLabel(tag) }}</Tag>
          </Space>
        </Collapse.Panel>
      </Collapse>
    </aside>
  </div>

  <FormModal
    :open="editOpen"
    :title="t('governance.glossaries.editTitle')"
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
      <Form.Item>
        <Checkbox v-model:checked="editForm.mutuallyExclusive">
          {{ t('governance.glossaries.exclusiveHint') }}
        </Checkbox>
      </Form.Item>
    </Form>
  </FormModal>

  <FormModal
    :open="createGlossaryOpen"
    :title="t('governance.glossaries.createTitle')"
    :ok-text="t('crud.create')"
    :cancel-text="t('crud.cancel')"
    :confirm-loading="creatingGlossary"
    @ok="onCreateGlossary" @cancel="createGlossaryOpen = false">
    <Form layout="vertical">
      <Form.Item :label="t('crud.name')" required>
        <Input v-model:value="glossaryForm.name" data-testid="create-glossary-name" />
      </Form.Item>
      <Form.Item :label="t('crud.description')" required>
        <Input.TextArea
          v-model:value="glossaryForm.description"
          data-testid="create-glossary-description"
          :rows="3"
        />
      </Form.Item>
      <Form.Item :label="t('crud.displayName')" :extra="t('crud.displayNameHelp')">
        <Input v-model:value="glossaryForm.displayName" />
      </Form.Item>
      <Form.Item>
        <Checkbox v-model:checked="glossaryForm.mutuallyExclusive">
          {{ t('governance.glossaries.exclusiveHint') }}
        </Checkbox>
      </Form.Item>
    </Form>
  </FormModal>

  <FormModal
    :open="createTermOpen"
    :title="editingTerm ? t('terms.editTitle') : t('governance.glossaries.createTermTitle')"
    :ok-text="editingTerm ? t('crud.save') : t('crud.create')"
    :cancel-text="t('crud.cancel')"
    :confirm-loading="creatingTerm"
    @ok="onCreateTerm" @cancel="createTermOpen = false; editingTerm = null">
    <Form layout="vertical">
      <Form.Item :label="t('crud.name')" required>
        <Input v-model:value="termForm.name" data-testid="create-term-name" :disabled="Boolean(editingTerm)" />
      </Form.Item>
      <Form.Item :label="t('crud.description')" required>
        <Input.TextArea v-model:value="termForm.description" data-testid="create-term-description" :rows="3" />
      </Form.Item>
      <Form.Item :label="t('crud.displayName')" :extra="t('crud.displayNameHelp')">
        <Input v-model:value="termForm.displayName" />
      </Form.Item>
      <Form.Item :label="t('governance.glossaries.parentTerm')">
        <Select v-model:value="termForm.parent" allow-clear>
          <Select.Option v-for="term in terms" :key="term.id" :value="term.fullyQualifiedName || term.name">
            {{ entityLabel(term) }}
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
  <RenameDisplayNameModal
    v-if="glossary && isRenameOpen"
    v-model:open="isRenameOpen"
    :name="glossary.name"
    :display-name="glossary.displayName"
    @save="onRenameGlossary"
  />
  <ImportOntologyModal
    v-if="isOntologyImportOpen"
    v-model:open="isOntologyImportOpen"
    :glossary-name="glossary?.fullyQualifiedName || glossary?.name || ''"
    @success="() => { if (id) void loadDetail(id); }"
  />
</template>

<style scoped>
.glossary {
  display: grid;
  grid-template-columns: minmax(200px, 240px) minmax(0, 1fr) minmax(220px, 280px);
  gap: 12px;
  align-items: stretch;
  min-height: calc(100vh - 120px);
}
.glossary--embedded {
  grid-template-columns: minmax(0, 1fr) minmax(220px, 280px);
  min-height: 0;
  height: 100%;
  overflow: hidden;
}
.glossary__pane {
  border: 1px solid var(--sm-border-secondary);
  border-radius: var(--sm-border-radius);
  background: var(--sm-bg-container);
  padding: 12px;
  min-width: 0;
}
.glossary__pane--list,
.glossary__pane--rail {
  overflow: auto;
}
.glossary__list-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 8px;
}
.glossary__list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.glossary__list-item {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 10px;
  border-radius: var(--sm-border-radius);
  cursor: pointer;
  color: var(--sm-text-primary);
}
.glossary__list-item:hover,
.glossary__list-item--active {
  background: var(--sm-color-primary-bg);
  box-shadow: inset 3px 0 0 var(--sm-color-primary);
  color: var(--sm-color-primary);
}
.glossary__list-icon {
  flex-shrink: 0;
}
.glossary__list-label {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.glossary__header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 8px;
}
.glossary__crumb {
  margin-bottom: 4px;
}
.glossary__title {
  margin: 0 !important;
}
.glossary__fqn {
  display: flex;
  align-items: center;
  gap: 4px;
}
.glossary__alert {
  margin-bottom: 12px;
}
.glossary__description {
  margin-bottom: 12px;
}
.glossary__section-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.glossary__terms-toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 12px;
}
.glossary__search {
  max-width: 280px;
  flex: 1 1 200px;
}
.glossary__term-link {
  color: var(--sm-color-primary);
  font-weight: 500;
}
.glossary__term-fqn {
  margin: 2px 0 0;
  font-size: 12px;
}
.glossary__pager {
  display: flex;
  justify-content: center;
  margin-top: 12px;
}
.glossary__rail-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  width: 100%;
  padding-right: 4px;
}
@media (max-width: 1100px) {
  .glossary {
    grid-template-columns: 1fr;
  }
}
</style>
