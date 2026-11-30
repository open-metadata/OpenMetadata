<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue';
import { useI18n } from 'vue-i18n';
import { useRouter } from 'vue-router';
import {Button, Checkbox, Descriptions, Form, Input, Select, Switch, Tooltip, message} from 'ant-design-vue';
import SmTable from '@/components/shared/SmTable.vue';
import SmDrawer from '@/components/shared/SmDrawer.vue';
import { deleteClassification, exportClassificationInCSVFormat, getClassification, patchClassification, updateClassification } from '@/api/classifications';
import { markCsvJobOwned } from '@/api/csvJobs';
import GovernanceManageMenu, { type GovernanceManageMenuItem } from '@/components/governance/GovernanceManageMenu.vue';
import { getClassificationVersionPath } from '@/catalog/versionPaths';
import { confirmDelete } from '@/features/crud/confirmDelete';
import { setFieldPatch } from '@/admin/jsonPatch';
import { createTag, listTags, patchTag } from '@/api/tags';
import { useEntityPermissions } from '@/composables/useEntityPermissions';
import EntityDetailShell from '@/features/crud/EntityDetailShell.vue';
import { entityLabel } from '@/features/crud/paging';
import type { EntityBreadcrumb, EntityDetailTab } from '@/features/crud/types';
import { usePermissionStore } from '@/stores/permissions';
import type { Classification, ClassificationTag } from '@/types/governance';

const props = defineProps<{
  id: string;
  isVersionView?: boolean;
  currentClassification?: Classification;
}>();
const { t } = useI18n();
const router = useRouter();
const loading = ref(false);
const errorMessage = ref('');
const classification = ref<Classification | null>(null);
// Same upstream isEditable rule as the tag view (see TagDetailView): disabled
// revokes Edit; Delete is not an Edit* operation and keeps its own gate.
const isEditable = computed(
  () => !!classification.value && classification.value.disabled !== true && !props.isVersionView,
);

/**
 * P1 dual line (pin TagsPage.tsx:120-130 + ClassificationDetails.tsx):
 * the composable fetches the classification's permissions by id — the
 * same identifier pin passes — and derives the flags; a fetch failure
 * is toasted once via the error watcher and the flags stay all-false
 * (fail-closed). Disabled is deliberately NOT folded into the
 * derivation: pin's enable/disable toggle (handleEnableDisableClassificationClick,
 * ClassificationDetails.tsx:437-447) is the edit path and works both
 * ways, so the Switch must stay usable to re-enable; disabled is
 * applied as a separate conjunct where pin applies it (edit button,
 * ClassificationDetails.tsx:360-365).
 */
const permissionStore = usePermissionStore();
const classificationPermissions = useEntityPermissions('classification', () => ({ id: props.id }));
const canEditClassification = computed(
  () => permissionStore.isAdminUser || classificationPermissions.canEditAll.value,
);
const canDeleteClassification = computed(
  () => permissionStore.isAdminUser || classificationPermissions.canDelete.value,
);
// Pin TagsPage.tsx:535-539: createTagsPermission = checkPermission(Create,
// TAG, permissions) || classificationCanEditAll. The TAG leg is a
// resource fetch; the classification leg is the entity flag above.
const tagResourceOps = ref<Record<string, boolean>>({});
const canCreateTag = computed(
  () =>
    permissionStore.isAdminUser ||
    tagResourceOps.value.Create === true ||
    classificationPermissions.canEditAll.value,
);
/**
 * Pin ClassificationDetails getTagsTableColumn
 * (ClassificationUtils.tsx:45-58): the per-tag disable toggle is gated
 * by the classification's EditAll, and never renders enabled on a
 * disabled classification. The composable fails closed (flags
 * all-false until the fetch resolves); no `deleted` input — pin's gate
 * does not include deleted.
 */
const canToggleDisable = computed(
  () =>
    !props.isVersionView &&
    classificationPermissions.canEditAll.value &&
    classification.value?.disabled !== true,
);
watch(
  () => classificationPermissions.error.value,
  (error) => {
    if (error) {
      message.error(error instanceof Error ? error.message : t('crud.loadFailed'));
    }
  },
);

async function checkTagPermission(): Promise<void> {
  try {
    tagResourceOps.value = await permissionStore.getResourcePermission('tag');
  } catch {
    tagResourceOps.value = {};
  }
}

const tags = ref<ClassificationTag[]>([]);
const activeTab = ref('overview');
const editOpen = ref(false);
const createTagOpen = ref(false);
const saving = ref(false);
const creating = ref(false);
const editForm = reactive({
  displayName: '',
  description: '',
  mutuallyExclusive: false,
});
const tagForm = reactive({
  name: '',
  displayName: '',
  description: '',
  parent: undefined as string | undefined,
  mutuallyExclusive: false,
});

const breadcrumbs = computed<EntityBreadcrumb[]>(() => [
  { label: t('governance.classifications.title'), to: { name: 'governance-classifications' } },
  { label: entityLabel(classification.value) || t('governance.classifications.title') },
]);

const tabs = computed<EntityDetailTab[]>(() => [
  { key: 'overview', label: t('crud.overview'), testId: 'classification-tab-overview' },
  { key: 'tags', label: t('governance.classifications.tagsTab'), testId: 'classification-tab-tags' },
]);

const tagColumns = computed(() => [
  // Pin ClassificationUtils getTagsTableColumn: the disabled column is
  // first (before the tag name), title label.enabled, width 100.
  { title: t('label.enabled'), dataIndex: 'disabled', key: 'disabled', width: 100 },
  { title: t('crud.name'), dataIndex: 'name', key: 'name' },
  { title: t('crud.fqn'), dataIndex: 'fullyQualifiedName', key: 'fullyQualifiedName' },
  ...(props.isVersionView
    ? []
    : [{ title: t('governance.classifications.usage'), key: 'usageCount', width: 90 }]),
]);

async function loadTags(): Promise<void> {
  if (!classification.value) {
    tags.value = [];
    return;
  }
  const parent = classification.value.fullyQualifiedName || classification.value.name;
  tags.value = (await listTags({ parent, limit: 100 })).data;
}

watch(
  () => props.currentClassification,
  (snapshot) => {
    if (props.isVersionView && snapshot) {
      classification.value = snapshot;
      void loadTags();
    }
  },
);

async function load(): Promise<void> {
  loading.value = true;
  errorMessage.value = '';
  try {
    if (props.isVersionView && props.currentClassification) {
      classification.value = props.currentClassification;
    } else {
      classification.value = await getClassification(props.id);
    }
    await loadTags();
  } catch (error) {
    classification.value = null;
    tags.value = [];
    errorMessage.value = error instanceof Error ? error.message : t('crud.loadFailed');
  } finally {
    loading.value = false;
  }
}

async function onDeleteClassification(): Promise<void> {
  if (!classification.value || !isEditable.value || !canDeleteClassification.value) {
    return;
  }
  const confirmed = await confirmDelete({
    title: t('crud.deleteTitle'),
    content: t('crud.deleteConfirm', { name: classification.value.displayName || classification.value.name }),
    okText: t('crud.delete'),
    cancelText: t('crud.cancel'),
  });
  if (!confirmed) {
    return;
  }
  try {
    await deleteClassification(classification.value.id);
    message.success(t('crud.deletedName', { name: classification.value.displayName || classification.value.name }));
    await router.push({ name: 'governance-classifications' });
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('crud.deleteFailed'));
  }
}

async function onToggleDisabled(disabled: boolean): Promise<void> {
  if (!classification.value || !canEditClassification.value) {
    return;
  }
  const previous = classification.value.disabled === true;
  classification.value = { ...classification.value, disabled };
  try {
    await patchClassification(
      classification.value.id,
      setFieldPatch('/disabled', previous, disabled),
    );
    message.success(t('crud.updated'));
  } catch (error) {
    classification.value = { ...classification.value, disabled: previous };
    message.error(error instanceof Error ? error.message : t('crud.updateFailed'));
  }
}

/**
 * Pin TagsPage handleToggleDisable (TagsPage.tsx:476): flip the tag's
 * disabled flag via JSON Patch, then refresh the classification's tag
 * list. No optimistic update — the refresh is the source of truth.
 * On failure pin toasts server.entity-updating-error for the tag.
 */
async function onToggleTagDisabled(tag: ClassificationTag): Promise<void> {
  const previous = tag.disabled === true;
  try {
    await patchTag(tag.id, setFieldPatch('/disabled', previous, !previous));
    await loadTags();
  } catch {
    message.error(t('server.entity-updating-error', { entity: t('label.tag-lowercase') }));
  }
}

function toggleTooltipTitle(tag: ClassificationTag): string {
  if (canToggleDisable.value) {
    return tag.disabled === true ? t('label.enable') : t('label.disable');
  }
  return classification.value?.disabled === true
    ? t('message.disabled-classification-actions-message')
    : t('message.no-permission-for-action');
}

function onOpenVersions(): void {
  const fqn = classification.value?.fullyQualifiedName || classification.value?.name;
  if (!fqn) {
    return;
  }
  if (props.isVersionView) {
    void router.push({ name: 'classification-official', params: { fqn } });
    return;
  }
  void router.push(getClassificationVersionPath(fqn, String(classification.value?.version ?? '')));
}

function openEdit(): void {
  if (!classification.value) {
    return;
  }
  editForm.displayName = classification.value.displayName || '';
  editForm.description = classification.value.description || '';
  editForm.mutuallyExclusive = Boolean(classification.value.mutuallyExclusive);
  editOpen.value = true;
}

async function onSave(): Promise<void> {
  if (!classification.value || !isEditable.value || !canEditClassification.value) {
    return;
  }
  saving.value = true;
  try {
    await updateClassification({
      name: classification.value.name,
      description: editForm.description.trim(),
      displayName: editForm.displayName.trim() || undefined,
      mutuallyExclusive: editForm.mutuallyExclusive,
    });
    editOpen.value = false;
    message.success(t('governance.classifications.updated'));
    await load();
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('crud.updateFailed'));
  } finally {
    saving.value = false;
  }
}

async function onCreateTag(): Promise<void> {
  if (!classification.value || !isEditable.value || !canCreateTag.value) {
    return;
  }
  creating.value = true;
  try {
    const created = await createTag({
      name: tagForm.name.trim(),
      description: tagForm.description.trim(),
      classification: classification.value.fullyQualifiedName || classification.value.name,
      displayName: tagForm.displayName.trim() || undefined,
      parent: tagForm.parent,
      mutuallyExclusive: tagForm.mutuallyExclusive,
    });
    createTagOpen.value = false;
    message.success(t('governance.classifications.tagCreated', { name: created.name }));
    await load();
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('governance.classifications.tagCreateFailed'));
  } finally {
    creating.value = false;
  }
}

watch(
  () => props.id,
  () => {
    void load();
  },
);

onMounted(() => {
  void checkTagPermission();
  void load();
});

const isExportingClassification = ref(false);
const isTierClassification = computed(() => classification.value?.name === 'Tier');
const isSystemClassification = computed(() => classification.value?.provider === 'system');
const showDisableOption = computed(
  () =>
    Boolean(classification.value) &&
    !isTierClassification.value &&
    isSystemClassification.value &&
    canEditClassification.value,
);
const showEditOption = computed(
  () => Boolean(classification.value) && isEditable.value && canEditClassification.value,
);
const showExportOption = computed(
  () =>
    Boolean(classification.value) &&
    !isSystemClassification.value &&
    (permissionStore.isAdminUser ||
      classificationPermissions.canViewAll.value ||
      classificationPermissions.canEditAll.value),
);
const showImportOption = computed(
  () =>
    Boolean(classification.value) &&
    isEditable.value &&
    !isSystemClassification.value &&
    (permissionStore.isAdminUser || classificationPermissions.canEditAll.value),
);
const canDeleteClassificationInMenu = computed(
  () => Boolean(classification.value) && isEditable.value && canDeleteClassification.value,
);

async function onExportClassification(): Promise<void> {
  if (isExportingClassification.value || !classification.value) {
    return;
  }
  isExportingClassification.value = true;
  try {
    const fqn = classification.value.fullyQualifiedName || classification.value.name;
    const job = await exportClassificationInCSVFormat(fqn);
    if (job.jobId) {
      markCsvJobOwned(job.jobId);
    }
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('crud.loadFailed'));
  } finally {
    isExportingClassification.value = false;
  }
}

function onImportClassification(): void {
  if (!classification.value) {
    return;
  }
  const fqn = classification.value.fullyQualifiedName || classification.value.name;
  void router.push({ name: 'bulk-import', params: { entityType: 'classification', fqn } });
}

const manageMenuItems = computed<GovernanceManageMenuItem[]>(() => {
  if (props.isVersionView || !classification.value) {
    return [];
  }
  const items: GovernanceManageMenuItem[] = [];
  if (showEditOption.value) {
    items.push({
      key: 'edit-classification-button',
      id: 'edit-classification',
      name: t('label.edit'),
      description: t('label.update-entity', { entity: t('label.classification') }),
      onClick: openEdit,
    });
  }
  if (showDisableOption.value) {
    const disabled = classification.value.disabled === true;
    items.push({
      key: 'disable-button',
      id: 'enable-disable',
      name: disabled ? t('label.enable') : t('label.disable'),
      description: disabled
        ? t('message.enable-classification-description')
        : t('message.disable-classification-description'),
      onClick: () => { void onToggleDisabled(!disabled); },
    });
  }
  if (showImportOption.value) {
    items.push({
      key: 'import-button',
      id: 'import-button',
      name: t('label.import'),
      description: t('message.import-entity-help', { entity: t('label.tag-lowercase-plural') }),
      onClick: onImportClassification,
    });
  }
  if (showExportOption.value) {
    items.push({
      key: 'export-button',
      id: 'export-button',
      name: t('label.export'),
      description: t('message.export-entity-help', { entity: t('label.tag-lowercase-plural') }),
      onClick: () => { void onExportClassification(); },
    });
  }
  if (canDeleteClassificationInMenu.value) {
    items.push({
      key: 'delete-button',
      id: 'delete-button',
      name: t('label.delete'),
      description: t('message.delete-entity-type-action-description', { entityType: t('label.classification') }),
      danger: true,
      onClick: () => { void onDeleteClassification(); },
    });
  }
  return items;
});

</script>

<template>
  <EntityDetailShell
    :title="entityLabel(classification) || t('governance.classifications.title')"
    :name="classification?.name"
    :fqn="classification?.fullyQualifiedName"
    :lead="t('governance.classifications.lead')"
    :loading="loading"
    :error="errorMessage"
    :empty="!classification && !loading && !errorMessage"
    :breadcrumbs="breadcrumbs"
    :tabs="classification ? tabs : []"
    v-model:active-tab="activeTab"
  >
    <template #actions>
      <Button
        v-if="!isVersionView"
        :disabled="!classification || !isEditable || !canCreateTag"
        data-testid="create-tag"
        @click="createTagOpen = true"
      >
        {{ t('governance.classifications.createTag') }}
      </Button>
      <Tooltip
        :title="t(isVersionView ? 'label.exit-version-history' : 'label.version-plural-history')"
      >
        <Button :disabled="!classification" data-testid="version-button" @click="onOpenVersions">
          {{ classification?.version ?? t('governance.versions.openVersions') }}
        </Button>
      </Tooltip>
      <GovernanceManageMenu
        v-if="!isVersionView"
        :items="manageMenuItems"
        :entity-label="t('label.classification')"
      />
    </template>
    <template #overview>
      <Descriptions v-if="classification" bordered :column="1" size="small">
        <Descriptions.Item :label="t('crud.name')">{{ classification.name }}</Descriptions.Item>
        <Descriptions.Item :label="t('crud.description')">{{ classification.description || '—' }}</Descriptions.Item>
        <Descriptions.Item :label="t('governance.classifications.exclusive')">
          {{ classification.mutuallyExclusive ? t('crud.yes') : t('crud.no') }}
        </Descriptions.Item>
      </Descriptions>
    </template>
    <template #tags>
      <SmTable
        row-key="id"
        test-id="classification-tags-table"
        :columns="tagColumns"
        :data-source="tags"
        :pagination="false"
        size="small"
      >
        <template #bodyCell="{ column, record }">
          <template v-if="column.key === 'disabled'">
            <Tooltip :title="toggleTooltipTitle(record as ClassificationTag)" placement="top">
              <Switch
                :checked="(record as ClassificationTag).disabled !== true"
                :disabled="!canToggleDisable"
                :data-testid="`tag-disable-toggle-${(record as ClassificationTag).name}`"
                @change="() => onToggleTagDisabled(record as ClassificationTag)"
              />
            </Tooltip>
          </template>
          <template v-else-if="column.key === 'name'">
            <a
              href="#"
              @click.prevent="router.push({ name: 'governance-tag', params: { id: (record as ClassificationTag).id } })"
            >
              {{ entityLabel(record as ClassificationTag) }}
            </a>
          </template>
          <template v-else-if="column.key === 'usageCount'">
            {{ (record as ClassificationTag).usageCount ?? '—' }}
          </template>
        </template>
      </SmTable>
    </template>
  </EntityDetailShell>
  <SmDrawer
    :open="editOpen"
    :title="t('governance.classifications.editTitle')"
    :ok-text="t('crud.edit')"
    :cancel-text="t('crud.cancel')"
    :confirm-loading="saving"
    @ok="onSave"
    @cancel="editOpen = false"
  >
    <Form layout="vertical">
      <Form.Item :label="t('crud.displayName')" :extra="t('crud.displayNameHelp')">
        <Input v-model:value="editForm.displayName" />
      </Form.Item>
      <Form.Item :label="t('crud.description')" required>
        <Input.TextArea v-model:value="editForm.description" :rows="3" />
      </Form.Item>
      <Form.Item>
        <Checkbox v-model:checked="editForm.mutuallyExclusive">
          {{ t('governance.classifications.exclusiveEdit') }}
        </Checkbox>
      </Form.Item>
    </Form>
  </SmDrawer>
  <SmDrawer
    :open="createTagOpen"
    :title="t('governance.classifications.createTagTitle')"
    :ok-text="t('crud.create')"
    :cancel-text="t('crud.cancel')"
    :confirm-loading="creating"
    @ok="onCreateTag"
    @cancel="createTagOpen = false"
  >
    <Form layout="vertical">
      <Form.Item :label="t('crud.name')" required>
        <Input v-model:value="tagForm.name" data-testid="create-tag-name" />
      </Form.Item>
      <Form.Item :label="t('crud.description')" required>
        <Input.TextArea v-model:value="tagForm.description" :rows="3" />
      </Form.Item>
      <Form.Item :label="t('crud.displayName')" :extra="t('crud.displayNameHelp')">
        <Input v-model:value="tagForm.displayName" />
      </Form.Item>
      <Form.Item :label="t('governance.classifications.parentTag')">
        <Select v-model:value="tagForm.parent" allow-clear>
          <Select.Option v-for="tag in tags" :key="tag.id" :value="tag.fullyQualifiedName || tag.name">
            {{ entityLabel(tag) }}
          </Select.Option>
        </Select>
      </Form.Item>
      <Form.Item>
        <Checkbox v-model:checked="tagForm.mutuallyExclusive">
          {{ t('governance.classifications.childExclusive') }}
        </Checkbox>
      </Form.Item>
    </Form>
  </SmDrawer>
</template>
