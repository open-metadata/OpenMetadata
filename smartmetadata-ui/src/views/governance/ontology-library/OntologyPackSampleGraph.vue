<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { useI18n } from 'vue-i18n';
import { Button, Typography } from 'ant-design-vue';
import { getOntologyPackSample, type OntologyPackSample } from '@/api/ontology';
import { layoutOntologyPackSample } from '@/features/ontology/ontologyPackSampleGraph.utils';

const props = defineProps<{
  packId: string;
  selectedModuleIds: string[];
}>();

const { t } = useI18n();
const sample = ref<OntologyPackSample>();
const state = ref<'loading' | 'error' | 'ready'>('loading');
const retry = ref(0);
const selection = computed(() => props.selectedModuleIds.join(','));

watch(
  [() => props.packId, selection, retry],
  (_, __, onCleanup) => {
    if (!selection.value) {
      sample.value = undefined;
      state.value = 'ready';
      return;
    }
    let stale = false;
    state.value = 'loading';
    void getOntologyPackSample(props.packId, selection.value.split(','))
      .then((result) => {
        if (!stale) {
          sample.value = result;
          state.value = 'ready';
        }
      })
      .catch(() => {
        if (!stale) {
          state.value = 'error';
        }
      });
    onCleanup(() => {
      stale = true;
    });
  },
  { immediate: true },
);

const layout = computed(() =>
  sample.value
    ? layoutOntologyPackSample({
        concepts: sample.value.concepts.map((concept) => ({
          iri: concept.iri || concept.name,
          label: concept.label || concept.name,
        })),
        relations: sample.value.relations ?? [],
      })
    : null,
);

const truncated = computed(() => {
  const current = sample.value;
  return Boolean(current && current.concepts.length < (current.conceptCount ?? 0));
});
</script>

<template>
  <Typography.Text v-if="!selection" type="secondary">
    {{ t('message.ontology-pack-select-modules') }}
  </Typography.Text>
  <Typography.Text v-else-if="state === 'loading'" type="secondary">
    {{ t('label.loading') }}
  </Typography.Text>
  <div v-else-if="state === 'error' || !sample" style="display: flex; align-items: center; gap: 8px">
    <Typography.Text type="secondary">{{ t('message.ontology-pack-sample-error') }}</Typography.Text>
    <Button size="small" @click="retry += 1">{{ t('label.retry') }}</Button>
  </div>
  <div v-else-if="layout" class="ontology-pack-sample" style="display: flex; flex-direction: column; gap: 8px">
    <div class="ontology-pack-sample__canvas">
      <svg
        class="ontology-pack-sample__svg"
        data-testid="ontology-pack-sample"
        preserveAspectRatio="xMidYMin meet"
        role="img"
        :aria-label="
          t('message.ontology-pack-sample-graph', {
            concepts: sample.conceptCount,
            relations: sample.relationCount,
          })
        "
        :style="{ minWidth: `${layout.width}px` }"
        :viewBox="`0 0 ${layout.width} ${layout.height}`"
      >
        <defs>
          <marker
            id="ontology-pack-sample-arrow"
            markerHeight="6"
            markerWidth="6"
            orient="auto-start-reverse"
            refX="5"
            refY="3"
          >
            <path d="M 0 0 L 6 3 L 0 6 Z" fill="currentColor" />
          </marker>
        </defs>
        <path
          v-for="(edge, index) in layout.edges"
          :key="`${edge.sourceIri}-${edge.propertyIri}-${edge.targetIri}`"
          :d="edge.path"
          :data-testid="`ontology-pack-sample-edge-${index}`"
          fill="none"
          marker-end="url(#ontology-pack-sample-arrow)"
          stroke="currentColor"
          stroke-width="2"
        >
          <title>{{ edge.label }}</title>
        </path>
        <g
          v-for="(node, index) in layout.nodes"
          :key="node.iri"
          :data-testid="`ontology-pack-sample-node-${index}`"
          :transform="`translate(${node.x - layout.nodeWidth / 2}, ${node.y - layout.nodeHeight / 2})`"
        >
          <rect
            class="ontology-pack-sample__node"
            :height="layout.nodeHeight"
            rx="8"
            :width="layout.nodeWidth"
          />
          <text
            class="ontology-pack-sample__label"
            dominant-baseline="middle"
            font-size="13"
            text-anchor="middle"
            :x="layout.nodeWidth / 2"
            :y="layout.nodeHeight / 2"
          >
            {{ node.label.length > 20 ? `${node.label.slice(0, 19)}…` : node.label }}
          </text>
          <title>{{ node.label }}</title>
        </g>
      </svg>
    </div>
    <Typography.Text v-if="truncated" type="secondary" style="font-size: 12px">
      {{
        t('message.ontology-pack-sample-truncated', {
          shown: sample.concepts.length,
          total: sample.conceptCount,
        })
      }}
    </Typography.Text>
  </div>
</template>
