<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { useI18n } from 'vue-i18n';
import { Alert, Button, Card, Select, Typography, message } from 'ant-design-vue';
import { getOntology, previewNativeOntologyPack } from '@/api/ontology';
import { useAuthStore } from '@/stores/auth';
import type { Ontology, OntologyPack, OntologyPackInstallationRecord } from '@/types/ontology';
import { useNativeOntologyInstall } from '@/features/ontology/useNativeOntologyInstall';
import {
  defaultModuleIds,
  selectedModuleTotals,
  updateModuleSelection,
} from '@/features/ontology/ontologyLibrary.utils';
import { resolveNativeLibraryTarget } from '@/features/ontology/ontologyNativeImport.utils';
import { nativeLibraryOntologyRequest } from '@/features/ontology/ontologyNativeLibraryDetail.utils';
import OntologyLibraryDetail from './OntologyLibraryDetail.vue';
import './ontologyLibrary.css';

const props = defineProps<{
  pack: OntologyPack;
  ontologies: Ontology[];
  initialOntology?: Ontology;
  canCreate: boolean;
  installedIn: OntologyPackInstallationRecord[];
}>();

const emit = defineEmits<{
  back: [];
  created: [ontology: Ontology];
  applied: [ontology: Ontology];
  completed: [completion: { ontology: Ontology; moduleIds: string[]; outcome: 'applied' | 'unchanged' }];
  openOntology: [ontology: Ontology];
  busyChange: [busy: boolean];
}>();

const { t } = useI18n();
const authStore = useAuthStore();
const currentUserId = computed(() => authStore.user?.id as string | undefined);
const targetId = ref(props.initialOntology?.id ?? 'new');
const selectedTarget = ref<Ontology | undefined>(props.initialOntology);
const selectedModuleIds = ref(defaultModuleIds(props.pack));
const localError = ref<string>();

const install = useNativeOntologyInstall({
  canCreate: computed(() => props.canCreate),
  resolveNew: async (request, isRetry) => {
    const created = await resolveNativeLibraryTarget(request, isRetry);
    emit('created', created);
    return created;
  },
  plan: (target) =>
    previewNativeOntologyPack(target.id, props.pack.id ?? '', {
      moduleIds: selectedModuleIds.value,
    }),
  onInstalled: (ontology, outcome) => {
    emit('completed', {
      ontology,
      moduleIds: [...selectedModuleIds.value],
      outcome,
    });
    if (outcome === 'applied') {
      emit('applied', ontology);
    }
  },
});

const availableOntologies = computed(() => {
  const byId = new Map(props.ontologies.map((ontology) => [ontology.id, ontology]));
  [props.initialOntology, selectedTarget.value, install.target.value].forEach((ontology) => {
    if (ontology) {
      byId.set(ontology.id, ontology);
    }
  });
  return [...byId.values()].filter((ontology) => !ontology.deleted);
});

const totals = computed(() => selectedModuleTotals(props.pack, selectedModuleIds.value));
const isBusy = computed(() => install.isBusy.value);
const isLocked = computed(() => install.isLocked.value);
const canEditTarget = computed(() => install.canEditTarget.value);
const isPermissionLoading = computed(() => install.isPermissionLoading.value);
const installError = computed(() => install.error.value);

watch(isBusy, (busy) => emit('busyChange', busy), { immediate: true });

watch(install.target, (ontology) => {
  if (ontology) {
    selectedTarget.value = ontology;
    targetId.value = ontology.id;
  }
});

const isInstallDisabled = computed(() => {
  if (isBusy.value || !selectedModuleIds.value.length) {
    return true;
  }
  if (targetId.value === 'new' && !(selectedTarget.value ?? install.target.value)) {
    return !props.canCreate || !currentUserId.value;
  }
  return !canEditTarget.value;
});

const isTargetDenied = computed(() => {
  const target = selectedTarget.value ?? install.target.value;
  return target ? !canEditTarget.value && !isPermissionLoading.value : !props.canCreate;
});

const onTargetChange = (id: string) => {
  if (isLocked.value || id == null) {
    return;
  }
  targetId.value = String(id);
  selectedTarget.value = availableOntologies.value.find((ontology) => ontology.id === id);
  localError.value = undefined;
};

const onInstall = async () => {
  localError.value = undefined;
  const existing = selectedTarget.value ?? install.target.value;
  if (targetId.value !== 'new' && existing) {
    await install.start({ kind: 'existing', ontology: existing });
    return;
  }
  if (!currentUserId.value || !props.pack.id) {
    return;
  }
  await install.start({
    kind: 'new',
    request: nativeLibraryOntologyRequest(props.pack, currentUserId.value),
  });
};

const onOpenInstalled = async (ontologyId: string) => {
  try {
    const ontology = await getOntology(ontologyId);
    emit('openOntology', ontology);
  } catch (error) {
    void message.error(error instanceof Error ? error.message : t('server.unexpected-error'));
  }
};

const onModuleChange = (moduleId: string, selected: boolean) => {
  if (!isLocked.value) {
    selectedModuleIds.value = updateModuleSelection(
      props.pack,
      selectedModuleIds.value,
      moduleId,
      selected,
    );
    localError.value = undefined;
  }
};
</script>

<template>
  <OntologyLibraryDetail
    native
    :pack="pack"
    :selected-module-ids="selectedModuleIds"
    :can-select-modules="!isLocked"
    :is-busy="isBusy"
    @back="emit('back')"
    @module-change="onModuleChange"
  >
    <template v-if="installedIn.length" #installed-in>
      <div class="ontology-library-installed-in">
        <Typography.Text type="secondary">{{ t('label.ontology-library-installed-in') }}</Typography.Text>
        <Button
          v-for="record in installedIn"
          :key="record.ontology.id"
          type="link"
          size="small"
          :data-testid="`ontology-library-installed-in-${record.ontology.id}`"
          @click="onOpenInstalled(record.ontology.id)"
        >
          {{ record.ontology.displayName ?? record.ontology.name }}
        </Button>
      </div>
    </template>
    <template #install-panel>
      <Alert
        v-if="!pack.bundled"
        type="warning"
        show-icon
        :message="t('message.ontology-pack-external-title')"
        :description="t('message.ontology-pack-external-description')"
      >
        <template #action>
          <Button size="small" :href="pack.sourceUrl" target="_blank" rel="noreferrer">
            {{ t('label.source') }}
          </Button>
        </template>
      </Alert>
      <Card v-else size="small">
        <Typography.Text style="display: block; margin-bottom: 8px">
          {{ t('label.install-to') }}
        </Typography.Text>
        <Select
          data-testid="ontology-library-target"
          style="width: 100%"
          :value="targetId"
          :disabled="isLocked"
          @change="onTargetChange"
        >
          <Select.Option
            value="new"
            :disabled="!canCreate || !currentUserId"
          >
            {{ t('label.new-ontology-for-pack', { name: pack.name }) }}
          </Select.Option>
          <Select.Option v-for="ontology in availableOntologies" :key="ontology.id" :value="ontology.id">
            {{ ontology.displayName ?? ontology.name }}
          </Select.Option>
        </Select>
        <div class="ontology-library-native__counts" style="margin-top: 16px">
          <Card size="small" class="ontology-library-native__count">
            <div data-testid="ontology-pack-concept-count" style="font-size: 20px; font-weight: 600">
              {{ totals.concepts }}
            </div>
            <Typography.Text type="secondary" style="font-size: 12px">
              {{ t('label.concept-plural') }}
            </Typography.Text>
          </Card>
          <Card size="small" class="ontology-library-native__count">
            <div data-testid="ontology-pack-relationship-count" style="font-size: 20px; font-weight: 600">
              {{ totals.relationships }}
            </div>
            <Typography.Text type="secondary" style="font-size: 12px">
              {{ t('label.relation-plural') }}
            </Typography.Text>
          </Card>
        </div>
        <Alert
          v-if="isTargetDenied"
          type="warning"
          show-icon
          style="margin-top: 16px"
          :message="t('message.no-permission-for-action')"
        />
        <Button
          type="primary"
          data-testid="ontology-library-native-install"
          style="margin-top: 16px"
          :disabled="isInstallDisabled"
          :loading="isBusy"
          @click="onInstall"
        >
          {{ isLocked && !isBusy ? t('label.retry') : t('label.install-ontology') }}
        </Button>
        <Typography.Text type="secondary" style="display: block; margin-top: 8px; font-size: 12px">
          {{ t('message.ontology-library-customize-help') }}
        </Typography.Text>
        <Alert
          v-if="localError || install.error.value"
          type="error"
          show-icon
          style="margin-top: 12px"
          :message="localError || installError"
        />
        <Typography.Text type="secondary" style="display: block; margin-top: 16px; font-size: 12px">
          {{ pack.standard }}
        </Typography.Text>
      </Card>
    </template>
  </OntologyLibraryDetail>
</template>
