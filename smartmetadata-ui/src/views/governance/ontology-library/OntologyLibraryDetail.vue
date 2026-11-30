<script setup lang="ts">
import { computed } from 'vue';
import { useI18n } from 'vue-i18n';
import { Alert, Badge, Button, Card, Checkbox, Input, Typography } from 'ant-design-vue';
import type { OntologyPack, OntologyPackInstallResult } from '@/types/ontology';
import { selectedModuleTotals } from '@/features/ontology/ontologyLibrary.utils';
import OntologyPackIcon from './OntologyPackIcon.vue';
import OntologyPackSampleGraph from './OntologyPackSampleGraph.vue';
import './ontologyLibrary.css';

export type OntologyLibraryAction = 'dry-run' | 'install';

const props = withDefaults(
  defineProps<{
    pack: OntologyPack;
    selectedModuleIds: string[];
    canSelectModules: boolean;
    isBusy?: boolean;
    native?: boolean;
    canInstall?: boolean;
    activeAction?: OntologyLibraryAction;
    previewResult?: OntologyPackInstallResult;
    installedResult?: OntologyPackInstallResult;
    targetGlossaryName?: string;
  }>(),
  {
    canInstall: false,
    isBusy: false,
    native: false,
    targetGlossaryName: '',
  },
);

const emit = defineEmits<{
  back: [];
  moduleChange: [moduleId: string, selected: boolean];
  preview: [];
  install: [];
  openGlossary: [];
  'update:targetGlossaryName': [name: string];
}>();

const { t } = useI18n();
const totals = computed(() => selectedModuleTotals(props.pack, props.selectedModuleIds));
const moduleNames = computed(
  () => new Map(props.pack.modules.map((module) => [module.id ?? '', module.name])),
);
const canPreview = computed(
  () =>
    Boolean(props.pack.bundled) &&
    props.selectedModuleIds.length > 0 &&
    !props.native &&
    (props.targetGlossaryName ?? '').trim().length > 0,
);

const dependencyHint = (moduleId: string, dependencies: string[] | undefined) => {
  if (!dependencies?.length) {
    return undefined;
  }
  return t('message.ontology-pack-module-dependencies', {
    modules: dependencies.map((id) => moduleNames.value.get(id) ?? id).join(', '),
  });
};
</script>

<template>
  <div class="ontology-pack-detail" data-testid="ontology-pack-detail">
    <div class="ontology-pack-detail__top">
      <Button
        data-testid="ontology-library-back"
        size="small"
        :disabled="isBusy"
        @click="emit('back')"
      >
        {{ t('label.back-to-library') }}
      </Button>
      <Badge
        v-if="!native && installedResult"
        color="green"
        :text="`${t('label.installed')} · ${installedResult.version}`"
      />
    </div>
    <div class="ontology-pack-detail__heading">
      <OntologyPackIcon :pack="pack" />
      <div>
        <h3 aria-level="3" role="heading" style="margin: 0; font-size: 20px; font-weight: 600">
          {{ pack.name }}
        </h3>
        <Typography.Text type="secondary">{{ pack.description }}</Typography.Text>
      </div>
    </div>
    <Badge
      color="green"
      :text="t('label.ontology-library-aligned-to', { standard: pack.abbreviation })"
    />
    <slot name="installed-in" />
    <div class="ontology-pack-detail__layout">
      <div class="ontology-pack-detail__main">
        <Card size="small">
          <Typography.Text type="secondary" style="font-size: 12px; font-weight: 500">
            {{ t('label.graph-preview') }}
          </Typography.Text>
          <OntologyPackSampleGraph
            v-if="pack.id"
            :pack-id="pack.id"
            :selected-module-ids="selectedModuleIds"
          />
          <div style="margin-top: 16px">
            <Typography.Text type="secondary" style="font-size: 12px; font-weight: 500">
              {{ t('label.module-plural') }}
            </Typography.Text>
            <Card
              v-for="module in pack.modules"
              :key="module.id || module.name"
              size="small"
              style="margin-top: 8px"
              :class="{ 'ontology-pack-module--selected': selectedModuleIds.includes(module.id ?? '') }"
            >
              <div class="ontology-pack-module">
                <Checkbox
                  :checked="selectedModuleIds.includes(module.id ?? '')"
                  :disabled="!canSelectModules || !pack.bundled || !module.id"
                  :data-testid="`ontology-module-${module.id}`"
                  @change="
                    (event) =>
                      module.id &&
                      emit('moduleChange', module.id, Boolean((event.target as HTMLInputElement).checked))
                  "
                >
                  <div>
                    <div>{{ module.name }}</div>
                    <Typography.Text
                      v-if="dependencyHint(module.id ?? '', module.dependencies)"
                      type="secondary"
                      style="font-size: 12px"
                    >
                      {{ dependencyHint(module.id ?? '', module.dependencies) }}
                    </Typography.Text>
                  </div>
                </Checkbox>
                <Typography.Text type="secondary" style="flex-shrink: 0; font-size: 12px">
                  {{ module.conceptCount }} {{ t('label.concept-plural').toLocaleLowerCase() }}
                </Typography.Text>
              </div>
            </Card>
            <div class="ontology-pack-links" style="margin-top: 16px">
              <Button type="link" size="small" :href="pack.sourceUrl" target="_blank" rel="noreferrer">
                {{ t('label.source') }}
              </Button>
              <Button type="link" size="small" :href="pack.licenseUrl" target="_blank" rel="noreferrer">
                {{ t('label.license') }}
              </Button>
              <Typography.Text type="secondary">{{ pack.license }}</Typography.Text>
              <Typography.Text type="secondary">
                {{ t('label.version') }} {{ pack.version }}
              </Typography.Text>
            </div>
          </div>
        </Card>
      </div>
      <div class="ontology-pack-detail__aside">
        <slot name="install-panel">
          <div>
            <Typography.Text data-testid="ontology-pack-concept-count">
              {{ totals.concepts }} {{ t('label.concept-plural') }}
            </Typography.Text>
            <Typography.Text
              data-testid="ontology-pack-relationship-count"
              style="display: block; margin-top: 8px"
            >
              {{ totals.relationships }} {{ t('label.relation-plural') }}
            </Typography.Text>
          </div>
          <Card v-if="pack.bundled && canInstall" size="small">
            <template #title>{{ t('label.install-to-new-glossary') }}</template>
            <Typography.Text type="secondary" style="display: block; margin-bottom: 12px">
              {{ t('message.ontology-pack-install-description') }}
            </Typography.Text>
            <Input
              :value="targetGlossaryName"
              data-testid="ontology-pack-target-glossary"
              :placeholder="t('message.ontology-pack-glossary-placeholder')"
              @update:value="emit('update:targetGlossaryName', $event)"
            >
              <template #addonBefore>{{ t('label.glossary-name') }}</template>
            </Input>
            <Alert
              v-if="previewResult"
              type="success"
              show-icon
              style="margin-top: 12px"
              :message="t('message.ontology-pack-dry-run-success')"
              :description="
                t('message.ontology-pack-import-counts', {
                  concepts: previewResult.conceptCount,
                  relationships: previewResult.relationshipCount,
                })
              "
            />
            <Alert
              v-if="installedResult"
              type="success"
              show-icon
              style="margin-top: 12px"
              :message="t('message.ontology-pack-installed-success')"
              :description="installedResult.targetGlossaryName"
            >
              <template #action>
                <Button
                  data-testid="ontology-pack-open-graph"
                  size="small"
                  @click="emit('openGlossary')"
                >
                  {{ t('label.open-graph') }}
                </Button>
              </template>
            </Alert>
            <div style="display: flex; justify-content: flex-end; gap: 12px; margin-top: 16px">
              <Button
                data-testid="ontology-pack-dry-run"
                size="small"
                :disabled="!canPreview || Boolean(activeAction)"
                :loading="activeAction === 'dry-run'"
                @click="emit('preview')"
              >
                {{ t('label.dry-run') }}
              </Button>
              <Button
                type="primary"
                data-testid="ontology-pack-install"
                size="small"
                :disabled="!previewResult || Boolean(activeAction)"
                :loading="activeAction === 'install'"
                @click="emit('install')"
              >
                {{ t('label.install') }}
              </Button>
            </div>
          </Card>
          <Alert
            v-else-if="pack.bundled"
            type="warning"
            show-icon
            :message="t('message.no-permission-for-action')"
          />
          <Alert
            v-else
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
        </slot>
      </div>
    </div>
  </div>
</template>
