<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.

  Official ManageButton / ManageMenu / ExtraTableDropdownOptions for
  table (and other AssetDetailView types): announcements, rename,
  import, export, delete — or restore when the entity is deleted.
-->
<script setup lang="ts">
import { computed, ref } from 'vue';
import { useI18n } from 'vue-i18n';
import { useRouter } from 'vue-router';
import { Button, Dropdown, Input, Menu, Modal, Tooltip, message } from 'ant-design-vue';
import { SettingOutlined } from '@ant-design/icons-vue';
import DeleteEntityModal from '@/features/crud/DeleteEntityModal.vue';
import RestoreEntityModal from '@/features/crud/RestoreEntityModal.vue';
import { deleteAsyncAsset, exportTableDetailsInCSV, restoreAsset } from '@/api/assetLifecycle';
import { patchAsset } from '@/api/entities';
import { setFieldPatch } from '@/admin/jsonPatch';
import type { AssetDetail } from '@/types/api';
import type { DeleteType } from '@/ingestion/serviceDelete';
import { getEncodedFqn } from '@/utils/fqnPaths';
import { getEntityName } from '@/utils/dataContract';
import { ANNOUNCEMENT_ENTITY_TYPES, tableParentSchemaPath } from '@/catalog/tableDetails';

const props = defineProps<{
  entityType: string;
  asset: AssetDetail;
  canDelete: boolean;
  canRestore: boolean;
  canEditDisplayName: boolean;
  canEditAll: boolean;
  canViewAll: boolean;
}>();

const emit = defineEmits<{
  announcements: [];
  reloaded: [];
}>();

const { t } = useI18n();
const router = useRouter();

const deleted = computed(() => props.asset.deleted === true);
const entityName = computed(() => getEntityName(props.asset));
const entityTypeLabel = computed(() => {
  const key = `label.${props.entityType}`;
  const translated = t(key);
  return translated === key ? props.entityType : translated;
});

const showAnnouncement = computed(
  () => ANNOUNCEMENT_ENTITY_TYPES.has(props.entityType) && !deleted.value,
);
const showRename = computed(() => props.canEditDisplayName && !deleted.value);
const showImport = computed(
  () => props.entityType === 'table' && props.canEditAll && !deleted.value,
);
const showExport = computed(
  () => props.entityType === 'table' && props.canViewAll && !deleted.value,
);

const renameOpen = ref(false);
const renameValue = ref('');
const renameSaving = ref(false);
const deleteOpen = ref(false);
const deleteLoading = ref(false);
const restoreOpen = ref(false);
const restoreLoading = ref(false);
const exportLoading = ref(false);

function openRename(): void {
  renameValue.value = props.asset.displayName || props.asset.name || '';
  renameOpen.value = true;
}

async function onRename(): Promise<void> {
  if (!props.asset.id) {
    return;
  }
  renameSaving.value = true;
  try {
    await patchAsset(
      props.entityType,
      props.asset.id,
      setFieldPatch('/displayName', props.asset.displayName, renameValue.value.trim()),
    );
    renameOpen.value = false;
    message.success(t('asset.updated'));
    emit('reloaded');
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('asset.updateFailed'));
  } finally {
    renameSaving.value = false;
  }
}

async function onDelete(deleteType: DeleteType): Promise<void> {
  if (!props.asset.id) {
    return;
  }
  deleteLoading.value = true;
  try {
    const hardDelete = deleteType === 'hard-delete';
    await deleteAsyncAsset(props.entityType, props.asset.id, {
      hardDelete,
      recursive: props.entityType === 'table',
    });
    deleteOpen.value = false;
    if (hardDelete && props.entityType === 'table') {
      await router.push(tableParentSchemaPath(props.asset.fullyQualifiedName));
    } else {
      emit('reloaded');
    }
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('asset.updateFailed'));
  } finally {
    deleteLoading.value = false;
  }
}

async function onRestore(): Promise<void> {
  if (!props.asset.id) {
    return;
  }
  restoreLoading.value = true;
  try {
    await restoreAsset(props.entityType, props.asset.id);
    restoreOpen.value = false;
    message.success(t('asset.updated'));
    emit('reloaded');
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('asset.updateFailed'));
  } finally {
    restoreLoading.value = false;
  }
}

function onImport(): void {
  void router.push(`/bulk/import/${props.entityType}/${getEncodedFqn(props.asset.fullyQualifiedName)}`);
}

async function onExport(): Promise<void> {
  exportLoading.value = true;
  try {
    await exportTableDetailsInCSV(props.asset.fullyQualifiedName);
    message.success(t('message.csv-export-started'));
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('asset.updateFailed'));
  } finally {
    exportLoading.value = false;
  }
}

function onMenuClick({ key }: { key: string | number }): void {
  switch (String(key)) {
    case 'restore-button':
      if (props.canRestore) {
        restoreOpen.value = true;
      }
      break;
    case 'announcement-button':
      emit('announcements');
      break;
    case 'rename-button':
      openRename();
      break;
    case 'import-button':
      onImport();
      break;
    case 'export-button':
      void onExport();
      break;
    case 'delete-button':
      if (props.canDelete) {
        deleteOpen.value = true;
      }
      break;
    default:
      break;
  }
}
</script>

<template>
  <div class="asset-manage" data-testid="manage-button-container">
    <Dropdown trigger="click" @click.stop>
      <Button data-testid="manage-button" type="default">
        <SettingOutlined />
        {{ t('label.manage-entity', { entity: entityTypeLabel }) }}
      </Button>
      <template #overlay>
        <Menu data-testid="manage-menu" @click="onMenuClick">
          <Menu.Item v-if="deleted" key="restore-button" :disabled="!canRestore" data-testid="restore-button">
            <Tooltip :title="canRestore ? undefined : t('message.no-permission-for-action')">
              <div>
                <div>{{ t('label.restore') }}</div>
                <div class="asset-manage__desc">
                  {{ t('message.restore-action-description', { entityType: entityTypeLabel }) }}
                </div>
              </div>
            </Tooltip>
          </Menu.Item>
          <Menu.Item v-if="showAnnouncement" key="announcement-button" data-testid="announcement-button">
            <div>{{ t('label.announcement-plural') }}</div>
            <div class="asset-manage__desc">{{ t('message.announcement-action-description') }}</div>
          </Menu.Item>
          <Menu.Item v-if="showRename" key="rename-button" data-testid="rename-button">
            <div>{{ t('label.rename') }}</div>
            <div class="asset-manage__desc">
              {{ t('message.update-displayName-entity', { entity: entityName }) }}
            </div>
          </Menu.Item>
          <Menu.Item v-if="showImport" key="import-button" data-testid="import-button">
            <div>{{ t('label.import') }}</div>
            <div class="asset-manage__desc">{{ t('message.import-entity-help', { entity: entityTypeLabel }) }}</div>
          </Menu.Item>
          <Menu.Item v-if="showExport" key="export-button" :disabled="exportLoading" data-testid="export-button">
            <div>{{ t('label.export') }}</div>
            <div class="asset-manage__desc">{{ t('message.export-entity-help', { entity: entityTypeLabel }) }}</div>
          </Menu.Item>
          <Menu.Item v-if="canDelete" key="delete-button" data-testid="delete-button">
            <div>{{ t('label.delete') }}</div>
            <div class="asset-manage__desc">
              {{ t('message.delete-entity-type-action-description', { entityType: entityTypeLabel }) }}
            </div>
          </Menu.Item>
        </Menu>
      </template>
    </Dropdown>

    <Modal
      :open="renameOpen"
      :title="t('label.edit-entity', { entity: t('label.display-name') })"
      :ok-text="t('label.save')"
      :cancel-text="t('crud.cancel')"
      :confirm-loading="renameSaving"
      data-testid="rename-entity-modal"
      @ok="onRename"
      @cancel="renameOpen = false"
    >
      <Input v-model:value="renameValue" data-testid="display-name-input" />
    </Modal>

    <DeleteEntityModal
      :open="deleteOpen"
      :entity-name="entityName"
      :entity-type-label="entityTypeLabel"
      :allow-soft-delete="!deleted"
      :loading="deleteLoading"
      @cancel="deleteOpen = false"
      @confirm="onDelete"
    />
    <RestoreEntityModal
      :open="restoreOpen"
      :entity-name="entityName"
      :entity-type-label="entityTypeLabel"
      :loading="restoreLoading"
      @cancel="restoreOpen = false"
      @confirm="onRestore"
    />
  </div>
</template>

<style scoped>
.asset-manage {
  display: inline-flex;
}
.asset-manage__desc {
  font-size: 12px;
  color: var(--sm-text-tertiary);
  white-space: normal;
  max-width: 280px;
}
</style>
