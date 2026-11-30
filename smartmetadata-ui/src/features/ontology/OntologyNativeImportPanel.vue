<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
/**
 * Official OntologyNativeImportPanel: detect/preview, then apply the
 * previewed change set under an edit lease (useNativeOntologyInstall /
 * useOntologyChangeSetApply). New-target create/recover uses official
 * getOntologyByName + nativeImportOntologyRequest; a successful new
 * import lands on `?ontology=` and drops concept/scope/draft.
 */
import { computed, onMounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { useI18n } from 'vue-i18n';
import { Button, Typography, message } from 'ant-design-vue';
import type { Ontology } from '@/types/ontology';
import type { CreateOntologyChangeSetRequest } from '@/types/ontologyEdit';
import type { NativeOntologyImportSummary } from '@/types/ontologyPublication';
import {
  detectNativeOntologyImportFormat,
  previewNativeOntologyImport,
  previewNativeOntologyImportWithoutTarget,
} from '@/api/ontologyRelease';
import { useAuthStore } from '@/stores/auth';
import { usePermissionStore } from '@/stores/permissions';
import { useNativeOntologyInstall } from '@/features/ontology/useNativeOntologyInstall';
import {
  hasImportableChanges,
  landOnImportedOntology,
  nativeImportOntologyRequest,
  resolveNativeLibraryTarget,
  type NativeInstallTarget,
} from '@/features/ontology/ontologyNativeImport.utils';

const props = defineProps<{
  canImport: boolean;
  ontology?: Ontology;
}>();
const emit = defineEmits<{ applied: []; busyChange: [boolean] }>();
const { t } = useI18n();
const route = useRoute();
const router = useRouter();
const authStore = useAuthStore();
const permissionStore = usePermissionStore();

const fileName = ref('');
const fileContent = ref('');
const isParsing = ref(false);
const summary = ref<NativeOntologyImportSummary>();
const previewChangeSet = ref<CreateOntologyChangeSetRequest>();
const detectedFormat = ref<string>();
const ontologyCreate = ref(false);

const currentUserId = computed(() => authStore.user?.id as string | undefined);
const canCreate = computed(
  () =>
    (permissionStore.isAdminUser || ontologyCreate.value) && Boolean(currentUserId.value),
);
const isNewTarget = computed(() => !props.ontology);
const canUseTarget = computed(() => (isNewTarget.value ? canCreate.value : props.canImport));

onMounted(async () => {
  try {
    const ops = await permissionStore.getResourcePermission('ontology');
    ontologyCreate.value = ops?.Create === true;
  } catch {
    ontologyCreate.value = false;
  }
});

const COUNT_TILES = [
  { id: 'new-concepts', label: 'label.new-concept-plural', count: 'newConcepts' },
  { id: 'relations', label: 'label.relation-plural', count: 'newRelations' },
  { id: 'new-properties', label: 'label.property-plural', count: 'newProperties' },
  { id: 'mappings', label: 'label.mapping-plural', count: 'newMappings' },
  { id: 'skipped', label: 'label.skipped', count: 'skippedDefinitions' },
] as const;

const install = useNativeOntologyInstall({
  canCreate: canCreate,
  resolveNew: resolveNativeLibraryTarget,
  plan: async (resolved) => {
    if (!isNewTarget.value && previewChangeSet.value) {
      return previewChangeSet.value;
    }
    const preview = await previewNativeOntologyImport(resolved.id, {
      data: fileContent.value,
      fileName: fileName.value,
    });
    if (!preview.changeSet) {
      throw new Error('A native import requires its ontology and working revision.');
    }
    return preview.changeSet as CreateOntologyChangeSetRequest;
  },
  onInstalled: (installed) => {
    void message.success(t('label.ontology-applied'));
    if (isNewTarget.value) {
      const next = landOnImportedOntology(
        new URLSearchParams(route.query as Record<string, string>),
        installed.id,
      );
      void router.replace({ query: Object.fromEntries(next.entries()) });
    }
    emit('applied');
  },
});

const isLocked = computed(() => install.isLocked.value);
const installBusy = computed(() => install.isBusy.value);
const installError = computed(() => install.error.value);
const isBusy = computed(() => isParsing.value || installBusy.value);
watch(isBusy, (busy) => emit('busyChange', busy), { immediate: true });

async function onFile(event: Event): Promise<void> {
  const file = (event.target as HTMLInputElement).files?.[0];
  if (!file || install.isLocked.value) {
    return;
  }
  if (file.size > 10 * 1024 * 1024) {
    void message.error(t('message.file-size-exceeded', { size: '10 MB' }));
    return;
  }
  fileName.value = file.name;
  fileContent.value = await file.text();
  summary.value = undefined;
  previewChangeSet.value = undefined;
  isParsing.value = true;
  try {
    const detection = await detectNativeOntologyImportFormat({
      data: fileContent.value.slice(0, 65536),
      fileName: file.name,
    });
    detectedFormat.value = detection.detectedFormat;
    const request = {
      data: fileContent.value,
      fileName: file.name,
      format: detection.detectedFormat,
    };
    if (props.ontology?.id) {
      const preview = await previewNativeOntologyImport(props.ontology.id, request);
      summary.value = preview.summary;
      previewChangeSet.value = preview.changeSet as CreateOntologyChangeSetRequest | undefined;
    } else {
      summary.value = await previewNativeOntologyImportWithoutTarget(request);
    }
  } catch (error) {
    void message.error(error instanceof Error ? error.message : t('server.unexpected-error'));
  } finally {
    isParsing.value = false;
  }
}

function onImport(): void {
  if (!summary.value || !fileName.value) {
    return;
  }
  let target: NativeInstallTarget | undefined;
  if (props.ontology) {
    target = { kind: 'existing', ontology: props.ontology };
  } else if (currentUserId.value) {
    target = {
      kind: 'new',
      request: nativeImportOntologyRequest(summary.value.ontologyLabel, fileName.value, currentUserId.value),
    };
  }
  if (target) {
    void install.start(target);
  }
}

const counts = computed(() => summary.value?.counts);
const canApply = computed(
  () =>
    Boolean(summary.value && hasImportableChanges(summary.value)) &&
    canUseTarget.value &&
    !isBusy.value,
);
</script>

<template>
  <div class="native-import">
    <input data-testid="ontology-native-import-input" type="file" :disabled="isLocked || !canUseTarget" @change="onFile" />
    <Typography.Text v-if="fileName">{{ fileName }}</Typography.Text>
    <Typography.Text v-if="detectedFormat" type="secondary">{{ detectedFormat }}</Typography.Text>
    <div v-if="summary" data-testid="ontology-native-import-result">
      <Typography.Paragraph>{{ t('message.native-import-nothing-persisted') }}</Typography.Paragraph>
      <div v-if="!ontology && summary.ontologyLabel">
        {{ t('message.native-import-new-ontology-named', { name: summary.ontologyLabel }) }}
      </div>
      <div class="tiles">
        <div v-for="tile in COUNT_TILES" :key="tile.id" class="tile">
          <div :data-testid="`ontology-native-import-count-${tile.id}`" class="tile-count">
            {{ counts ? counts[tile.count] : 0 }}
          </div>
          <div class="tile-label">{{ t(tile.label) }}</div>
        </div>
      </div>
    </div>
    <div v-if="installError" class="native-import-error">{{ installError }}</div>
    <div class="native-import-actions">
      <Button :loading="isParsing" :disabled="!fileContent">
        {{ t('label.dry-run-preview') }}
      </Button>
      <Button
        type="primary"
        data-testid="ontology-native-import-apply"
        :disabled="!canApply"
        :loading="installBusy"
        @click="onImport"
      >
        {{ isLocked ? t('label.retry') : t('label.import') }}
      </Button>
    </div>
  </div>
</template>

<style scoped>
.native-import { display: flex; flex-direction: column; gap: 12px; }
.tiles { display: flex; gap: 8px; flex-wrap: wrap; }
.tile {
  flex: 1 1 80px;
  border: 1px solid var(--sm-border-color);
  border-radius: 8px;
  padding: 8px;
  background: var(--sm-bg-container);
}
.tile-count { font-size: 20px; font-weight: 600; }
.tile-label { color: var(--sm-text-secondary, inherit); font-size: 12px; }
.native-import-actions { display: flex; gap: 8px; }
.native-import-error { color: var(--sm-error-color); }
</style>
