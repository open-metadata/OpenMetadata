<script setup lang="ts">
import { computed, ref } from 'vue';
import { useI18n } from 'vue-i18n';
import { Badge, Button, Card, Typography } from 'ant-design-vue';
import type { OntologyPack } from '@/types/ontology';
import { selectedModuleTotals } from '@/features/ontology/ontologyLibrary.utils';
import {
  ALL_FILTER_ID,
  INDUSTRY_LABEL_KEY,
  INDUSTRY_ORDER,
  PACK_PRESENTATION,
} from '@/features/ontology/ontologyLibraryCatalogue.constants';
import OntologyPackIcon from './OntologyPackIcon.vue';
import './ontologyLibrary.css';

const props = defineProps<{
  packs: OntologyPack[];
  installedPackIds?: string[];
}>();

const emit = defineEmits<{
  select: [pack: OntologyPack];
}>();

const { t } = useI18n();
const selectedFilterId = ref(ALL_FILTER_ID);
const installed = computed(() => props.installedPackIds ?? []);

const orderedPacks = computed(() =>
  [...props.packs].sort((a, b) => {
    const left = (a.id ? PACK_PRESENTATION[a.id]?.order : undefined) ?? Number.MAX_SAFE_INTEGER;
    const right = (b.id ? PACK_PRESENTATION[b.id]?.order : undefined) ?? Number.MAX_SAFE_INTEGER;
    return left - right;
  }),
);

const filters = computed(() => [
  { id: ALL_FILTER_ID, label: t('label.all') },
  ...INDUSTRY_ORDER.filter((industry) =>
    orderedPacks.value.some((pack) => pack.industry === industry),
  ).map((industry) => ({
    id: industry,
    label: t(INDUSTRY_LABEL_KEY[industry]),
  })),
]);

const visiblePacks = computed(() =>
  selectedFilterId.value === ALL_FILTER_ID
    ? orderedPacks.value
    : orderedPacks.value.filter((pack) => pack.industry === selectedFilterId.value),
);

const packTitle = (pack: OntologyPack) => {
  const presentation = pack.id ? PACK_PRESENTATION[pack.id] : undefined;
  return presentation ? t(presentation.titleKey) : pack.name;
};

const totalsOf = (pack: OntologyPack) =>
  selectedModuleTotals(
    pack,
    pack.modules.map((module) => module.id).filter((id): id is string => Boolean(id)),
  );

const isInstalled = (pack: OntologyPack) => Boolean(pack.id && installed.value.includes(pack.id));
</script>

<template>
  <div class="ontology-pack-catalogue" data-testid="ontology-pack-catalogue">
    <div class="ontology-pack-catalogue__filters" role="group" :aria-label="t('label.filter')">
      <Button
        v-for="filter in filters"
        :key="filter.id"
        size="small"
        :type="filter.id === selectedFilterId ? 'primary' : 'default'"
        :data-testid="`ontology-library-filter-${filter.id}`"
        @click="selectedFilterId = filter.id"
      >
        <Badge
          :color="filter.id === selectedFilterId ? 'blue' : 'default'"
          :text="filter.label"
        />
      </Button>
    </div>
    <div class="ontology-pack-catalogue__grid">
      <Card
        v-for="pack in visiblePacks"
        :key="pack.id || pack.name"
        size="small"
        :data-testid="`ontology-pack-${pack.id}`"
      >
        <div class="ontology-pack-card">
          <div class="ontology-pack-card__header">
            <OntologyPackIcon :pack="pack" />
            <div style="min-width: 0; flex: 1">
              <div class="ontology-pack-card__title-row">
                <h3 class="ontology-pack-card__title" aria-level="3" role="heading">
                  {{ packTitle(pack) }}
                </h3>
                <Badge v-if="isInstalled(pack)" color="green" :text="t('label.installed')" />
              </div>
              <p class="ontology-pack-card__standard">{{ pack.standard }}</p>
            </div>
          </div>
          <p class="ontology-pack-card__description">{{ pack.description }}</p>
          <div class="ontology-pack-card__footer">
            <p class="ontology-pack-card__counts">
              {{ totalsOf(pack).concepts }} {{ t('label.concept-plural').toLocaleLowerCase() }}
              ·
              {{ totalsOf(pack).relationships }} {{ t('label.relation-plural').toLocaleLowerCase() }}
            </p>
            <Button
              v-if="pack.bundled"
              type="link"
              size="small"
              :aria-label="`${t('label.view')} ${pack.name}`"
              :data-testid="`ontology-pack-details-${pack.id}`"
              @click="emit('select', pack)"
            >
              {{ t(isInstalled(pack) ? 'label.view' : 'label.install') }}
            </Button>
            <Button
              v-else
              type="link"
              size="small"
              :data-testid="`ontology-pack-source-${pack.id}`"
              :href="pack.sourceUrl"
              target="_blank"
              rel="noreferrer"
            >
              {{ t('label.source') }}
            </Button>
          </div>
        </div>
      </Card>
    </div>
  </div>
</template>
