<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { useI18n } from 'vue-i18n';
import { Alert, Badge, Button, Card, Modal, Typography, message } from 'ant-design-vue';
import { installOntologyPack } from '@/api/ontologyEdit';
import { listOntologyPacks } from '@/api/ontology';
import type {
  Ontology,
  OntologyPack,
  OntologyPackInstallResult,
  OntologyPackInstallationRecord,
} from '@/types/ontology';
import { defaultModuleIds, updateModuleSelection } from '@/features/ontology/ontologyLibrary.utils';
import type { OntologyLibraryAction } from './OntologyLibraryDetail.vue';
import OntologyLibraryCatalogue from './OntologyLibraryCatalogue.vue';
import OntologyLibraryDetail from './OntologyLibraryDetail.vue';
import OntologyNativeLibraryDetail from './OntologyNativeLibraryDetail.vue';
import './ontologyLibrary.css';

export type OntologyLibraryNativeProps = {
  ontologies: Ontology[];
  initialOntology?: Ontology;
  canCreate: boolean;
  onCreated?: (ontology: Ontology) => void;
  onApplied?: (ontology: Ontology) => void;
  onOpenOntology: (ontology: Ontology) => void;
};

const props = withDefaults(
  defineProps<{
    canInstall?: boolean;
    native?: OntologyLibraryNativeProps;
  }>(),
  { canInstall: false },
);

const emit = defineEmits<{
  close: [];
  openGlossary: [glossaryName: string];
}>();

const LIBRARY_DIALOG_WIDTH = 1120;
const { t } = useI18n();
const packs = ref<OntologyPack[]>([]);
const installations = ref<OntologyPackInstallationRecord[]>([]);
const selectedPack = ref<OntologyPack>();
const selectedModuleIds = ref<string[]>([]);
const targetGlossaryName = ref('');
const previewResult = ref<OntologyPackInstallResult>();
const installedResult = ref<OntologyPackInstallResult>();
const activeAction = ref<OntologyLibraryAction>();
const isLoading = ref(true);
const hasLoadError = ref(false);
const isNativeBusy = ref(false);
const isNative = computed(() => Boolean(props.native));
const presentation = computed(() => (isNative.value ? 'fullscreen' : 'dialog'));

const libraryTitle = computed(() => t('label.ontology-library'));
const sentenceCaseLibraryTitle = computed(() => {
  const title = libraryTitle.value;
  return `${title.charAt(0)}${title.slice(1).toLocaleLowerCase()}`;
});

const installedPackIds = computed(() => [
  ...new Set(installations.value.map((record) => record.installation.packId)),
]);
const installedCount = computed(() => installedPackIds.value.length);
const selectedInstallations = computed(() =>
  selectedPack.value?.id
    ? installations.value.filter((record) => record.installation.packId === selectedPack.value?.id)
    : [],
);

const loadPacks = async (showLoading = true) => {
  if (showLoading) {
    isLoading.value = true;
  }
  hasLoadError.value = false;
  try {
    const catalogue = await listOntologyPacks();
    packs.value = catalogue.packs;
    installations.value = isNative.value ? catalogue.installations ?? [] : [];
  } catch (error) {
    hasLoadError.value = true;
    void message.error(error instanceof Error ? error.message : t('server.unexpected-error'));
  } finally {
    if (showLoading) {
      isLoading.value = false;
    }
  }
};

watch(
  isNative,
  () => {
    void loadPacks();
  },
  { immediate: true },
);

const clearImportResults = () => {
  previewResult.value = undefined;
  installedResult.value = undefined;
};

const handleSelectPack = (pack: OntologyPack) => {
  selectedPack.value = pack;
  selectedModuleIds.value = defaultModuleIds(pack);
  targetGlossaryName.value = '';
  clearImportResults();
};

const handleBack = () => {
  selectedPack.value = undefined;
  selectedModuleIds.value = [];
  targetGlossaryName.value = '';
  clearImportResults();
};

const handleModuleChange = (moduleId: string, selected: boolean) => {
  if (props.canInstall && selectedPack.value) {
    selectedModuleIds.value = updateModuleSelection(
      selectedPack.value,
      selectedModuleIds.value,
      moduleId,
      selected,
    );
    clearImportResults();
  }
};

const handleTargetGlossaryChange = (name: string) => {
  targetGlossaryName.value = name;
  clearImportResults();
};

const executeInstall = async (dryRun: boolean) => {
  if (!props.canInstall || !selectedPack.value?.id) {
    return;
  }
  const action: OntologyLibraryAction = dryRun ? 'dry-run' : 'install';
  activeAction.value = action;
  try {
    const result = await installOntologyPack(selectedPack.value.id, {
      dryRun,
      moduleIds: selectedModuleIds.value,
      targetGlossaryName: targetGlossaryName.value.trim(),
    });
    if (dryRun) {
      previewResult.value = result;
      installedResult.value = undefined;
    } else {
      installedResult.value = result;
      void message.success(t('message.ontology-pack-installed-success'));
    }
  } catch (error) {
    void message.error(error instanceof Error ? error.message : t('server.unexpected-error'));
  } finally {
    activeAction.value = undefined;
  }
};

const handleOpenGlossary = () => {
  if (installedResult.value?.targetGlossaryName) {
    emit('openGlossary', installedResult.value.targetGlossaryName);
  }
};

const handleClose = () => {
  if (!isNativeBusy.value) {
    emit('close');
  }
};

const onNativeCompleted = (completion: {
  ontology: Ontology;
  moduleIds: string[];
  outcome: 'applied' | 'unchanged';
}) => {
  if (completion.outcome === 'applied') {
    void loadPacks(false);
  }
  isNativeBusy.value = false;
  selectedPack.value = undefined;
  void message.success(
    t(
      completion.outcome === 'unchanged'
        ? 'message.no-changes-to-save'
        : 'message.ontology-pack-installed-success',
    ),
  );
};
</script>

<template>
  <Modal
    open
    :width="LIBRARY_DIALOG_WIDTH"
    :footer="null"
    :closable="false"
    :mask-closable="!isNativeBusy"
    :keyboard="!isNativeBusy"
    :wrap-class-name="presentation === 'fullscreen' ? 'ontology-library-modal--fullscreen' : undefined"
    destroy-on-close
    @cancel="handleClose"
  >
    <div
      class="ontology-library"
      data-testid="ontology-library"
      role="dialog"
      aria-labelledby="ontology-library-title"
    >
      <div class="ontology-library__header">
        <div class="ontology-library__header-copy">
          <h2 id="ontology-library-title" class="ontology-library__title" aria-level="2" role="heading">
            {{ sentenceCaseLibraryTitle }}
          </h2>
          <p class="ontology-library__description">{{ t('message.ontology-library-description') }}</p>
        </div>
        <Badge
          v-if="native && installedCount > 0"
          color="green"
          data-testid="ontology-library-installed-count"
          :text="t('label.ontology-library-installed-count', { count: installedCount })"
        />
        <Button
          data-testid="ontology-library-close"
          size="small"
          :disabled="isNativeBusy"
          :title="t('label.close')"
          :aria-label="t('label.close')"
          @click="handleClose"
        >
          ×
        </Button>
      </div>
      <div class="ontology-library__body" :class="{ 'ontology-library__body--native': Boolean(native) }">
        <Card v-if="isLoading" data-testid="ontology-library-loading" size="small">
          <Typography.Text type="secondary">{{ t('label.loading') }}</Typography.Text>
        </Card>
        <Alert
          v-else-if="hasLoadError"
          type="error"
          show-icon
          :message="t('message.ontology-library-load-error')"
        >
          <template #action>
            <Button size="small" @click="loadPacks()">{{ t('label.retry') }}</Button>
          </template>
        </Alert>
        <OntologyNativeLibraryDetail
          v-else-if="selectedPack && native"
          :key="selectedPack.id"
          :pack="selectedPack"
          :ontologies="native.ontologies"
          :initial-ontology="native.initialOntology"
          :can-create="native.canCreate"
          :installed-in="selectedInstallations"
          @back="handleBack"
          @busy-change="isNativeBusy = $event"
          @created="native.onCreated?.($event)"
          @applied="native.onApplied?.($event)"
          @open-ontology="native.onOpenOntology"
          @completed="onNativeCompleted"
        />
        <OntologyLibraryDetail
          v-else-if="selectedPack"
          :pack="selectedPack"
          :selected-module-ids="selectedModuleIds"
          :can-select-modules="canInstall"
          :can-install="canInstall"
          :active-action="activeAction"
          :preview-result="previewResult"
          :installed-result="installedResult"
          :target-glossary-name="targetGlossaryName"
          @back="handleBack"
          @module-change="handleModuleChange"
          @preview="executeInstall(true)"
          @install="executeInstall(false)"
          @open-glossary="handleOpenGlossary"
          @update:target-glossary-name="handleTargetGlossaryChange"
        />
        <OntologyLibraryCatalogue
          v-else
          :packs="packs"
          :installed-pack-ids="installedPackIds"
          @select="handleSelectPack"
        />
      </div>
    </div>
  </Modal>
</template>
