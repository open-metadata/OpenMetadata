<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<!-- Official OntologyExplorer (glossary scope) as mounted by
     OntologyExplorerPage defaultModeContent: FilterToolbar, on-canvas
     模型/数据 + find-concept + export PNG/SVG + graph settings,
     ControlButtons, graphSearchHighlight, data-mode keep-canvas,
     official no-match copy, official filtered/hierarchy empty kinds,
     and official concept-draft / isEditMode embedding.
     Model-graph paging: this host already receives the full glossary /
     all-glossaries graph under the official 1500-term cap
     (glossaryGraph.MAX_GRAPH_TERMS / official fetchAllTermsForGlossary).
     Official FilterToolbar "加载更多" is incremental paging only for the
     global hook when scope==='global'; pre-fetching to that cap means a
     second in-toolbar model pager would be invented, so hasMoreTerms is
     not wired here. -->
<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { useI18n } from 'vue-i18n';
import { Button, Dropdown, Menu, message } from 'ant-design-vue';
import { DownOutlined } from '@ant-design/icons-vue';
import type { OntologyGraphData, OntologyGraphEdge, OntologyGraphNode } from './ontologyGraph';
import type { OntologyGraphSettings } from '@/types/ontologyDataGraph';
import { DEFAULT_ONTOLOGY_GRAPH_SETTINGS } from '@/types/ontologyDataGraph';
import type { Glossary, GlossaryTerm } from '@/types/governance';
import type { RelationshipType } from '@/api/relationshipTypes';
import { computeOntologySearchHighlight } from './ontologySearchHighlight';
import { buildOntologyTreeIndex } from './ontologyTree';
import { entityLabel } from '@/features/crud/paging';
import GraphSettingsPanel from './GraphSettingsPanel.vue';
import OntologyFilterToolbar from './OntologyFilterToolbar.vue';
import type { GraphViewMode } from './glossaryExplorerGraph';
import { filterGlossaryExplorerGraph } from './glossaryExplorerGraph';
import OntologyStudioGraphStage from './OntologyStudioGraphStage.vue';
import OntologyConceptDraftInspector from './OntologyConceptDraftInspector.vue';

const props = defineProps<{
  graph: OntologyGraphData;
  glossaries: Glossary[];
  relationshipTypes: RelationshipType[];
  selectedNodeId?: string | null;
  selectedEdgeId?: string | null;
  scopeKey?: string;
  surface: 'graph' | 'tree';
  isFetching?: boolean;
  hasMoreTerms?: boolean;
  loadedTermCount?: number;
  totalTermCount?: number;
  isLoadingMore?: boolean;
  showSettings?: boolean;
  showRail?: boolean;
  isAuthoringMode?: boolean;
  isEditMode?: boolean;
  conceptDraftId?: string;
  defaultConceptGlossaryId?: string;
}>();

const emit = defineEmits<{
  selectNode: [id: string | null];
  selectEdge: [edge: OntologyGraphEdge | null];
  nodeDblclick: [id: string];
  refresh: [];
  loadMore: [];
  'update:graphMode': [mode: 'model' | 'data'];
  conceptCreated: [concept: GlossaryTerm];
  conceptDraftClose: [];
}>();

const { t } = useI18n();
const viewMode = ref<GraphViewMode>('overview');
const isolatedOnly = ref(false);
const selectedGlossaryIds = ref<string[]>([]);
const selectedRelationTypes = ref<string[]>([]);
const search = ref('');
const graphMode = ref<'model' | 'data'>('model');
const settings = ref<OntologyGraphSettings>({ ...DEFAULT_ONTOLOGY_GRAPH_SETTINGS });
const stageRef = ref<{ exportAsPng?: () => Promise<void>; exportAsSvg?: () => Promise<void> } | null>(null);
const localConceptNode = ref<OntologyGraphNode | null>(null);
const handledConceptDraftId = ref<string | null>(null);

watch(graphMode, (mode) => emit('update:graphMode', mode));

watch(
  () => [props.conceptDraftId, props.defaultConceptGlossaryId] as const,
  ([draftId, glossaryId]) => {
    if (!draftId || handledConceptDraftId.value === draftId) {
      return;
    }
    handledConceptDraftId.value = draftId;
    localConceptNode.value = {
      glossaryId,
      id: draftId,
      isDraft: true,
      label: t('label.new-entity', { entity: t('label.concept') }),
      originalLabel: t('label.new-entity', { entity: t('label.concept') }),
      type: 'glossaryTerm',
    };
    emit('selectNode', draftId);
  },
  { immediate: true },
);

watch(
  () => props.conceptDraftId,
  (draftId) => {
    if (draftId) {
      return;
    }
    handledConceptDraftId.value = null;
    if (localConceptNode.value?.isDraft) {
      emit('selectNode', null);
    }
    localConceptNode.value = null;
  },
);

const glossaryOptions = computed(() =>
  props.glossaries.map((item) => ({ value: item.id, label: entityLabel(item) })),
);
const relationOptions = computed(() =>
  props.relationshipTypes.map((item) => ({
    value: item.name,
    label: item.displayName || item.name,
  })),
);

const graphWithDraft = computed(() => {
  if (!localConceptNode.value) {
    return props.graph;
  }
  return {
    ...props.graph,
    nodes: [...props.graph.nodes, localConceptNode.value],
  };
});

const visibleGraph = computed(() =>
  filterGlossaryExplorerGraph(graphWithDraft.value, {
    viewMode: viewMode.value,
    selectedGlossaryIds: selectedGlossaryIds.value,
    selectedRelationTypes: selectedRelationTypes.value,
    isolatedOnly: isolatedOnly.value,
  }),
);

const highlight = computed(() =>
  computeOntologySearchHighlight(
    visibleGraph.value.nodes,
    visibleGraph.value.edges,
    search.value,
    props.glossaries.map((item) => ({
      id: item.id,
      name: item.name,
      displayName: item.displayName,
      fullyQualifiedName: item.fullyQualifiedName,
      description: item.description,
    })),
    props.relationshipTypes,
  ),
);

const searchNoHit = computed(
  () =>
    search.value.trim().length > 0 &&
    highlight.value !== null &&
    highlight.value.highlightedNodeIds.length === 0,
);

const treeIndex = computed(() =>
  buildOntologyTreeIndex(
    visibleGraph.value,
    props.relationshipTypes.map((item) => item.name),
  ),
);

const emptyKind = computed(() => {
  if (searchNoHit.value || graphMode.value === 'data') {
    return null;
  }
  if (viewMode.value === 'hierarchy' && visibleGraph.value.edges.length === 0) {
    return 'hierarchy-empty' as const;
  }
  const hasRelationFilter = selectedRelationTypes.value.length > 0;
  const termToTermEdges = visibleGraph.value.edges.filter((edge) => {
    const fromType = visibleGraph.value.nodes.find((node) => node.id === edge.source)?.type;
    const toType = visibleGraph.value.nodes.find((node) => node.id === edge.target)?.type;
    return fromType !== 'dataAsset' && toType !== 'dataAsset';
  });
  if (hasRelationFilter && termToTermEdges.length === 0) {
    return 'filtered-relation-empty' as const;
  }
  const hasNoVisibleNodes = visibleGraph.value.nodes.length === 0;
  if (hasNoVisibleNodes) {
    const hasActiveFilter = selectedGlossaryIds.value.length > 0 || viewMode.value !== 'overview' || isolatedOnly.value;
    if (hasActiveFilter) {
      return 'filtered-active-empty' as const;
    }
    if (props.graph.nodes.length === 0) {
      return 'no-terms-empty' as const;
    }
  }
  return null;
});

const selectedIsDraft = computed(
  () => Boolean(props.selectedNodeId && localConceptNode.value && localConceptNode.value.id === props.selectedNodeId && localConceptNode.value.isDraft),
);

const showRailColumn = computed(() => Boolean(props.showRail || selectedIsDraft.value));

function clearAll(): void {
  viewMode.value = 'overview';
  isolatedOnly.value = false;
  selectedGlossaryIds.value = [];
  selectedRelationTypes.value = [];
  search.value = '';
}

function onDraftChange(update: Partial<OntologyGraphNode>): void {
  if (!localConceptNode.value?.isDraft) {
    return;
  }
  localConceptNode.value = { ...localConceptNode.value, ...update };
}

async function exportPng(): Promise<void> {
  try {
    await stageRef.value?.exportAsPng?.();
  } catch {
    message.error(t('ontology.browser.exportFailed'));
  }
}

async function exportSvg(): Promise<void> {
  try {
    await stageRef.value?.exportAsSvg?.();
  } catch {
    message.error(t('ontology.browser.exportFailed'));
  }
}
</script>

<template>
  <div class="ontology-explorer" data-testid="ontology-explorer" style="height: 100%">
    <OntologyFilterToolbar
      :view-mode="viewMode"
      :isolated-only="isolatedOnly"
      :glossary-options="glossaryOptions"
      :relation-options="relationOptions"
      :selected-glossary-ids="selectedGlossaryIds"
      :selected-relation-types="selectedRelationTypes"
      :has-more-terms="hasMoreTerms"
      :loaded-term-count="loadedTermCount"
      :total-term-count="totalTermCount"
      :is-loading="isFetching"
      :is-loading-more="isLoadingMore"
      @update:view-mode="viewMode = $event"
      @update:isolated-only="isolatedOnly = $event"
      @update:selected-glossary-ids="selectedGlossaryIds = $event"
      @update:selected-relation-types="selectedRelationTypes = $event"
      @load-more="emit('loadMore')"
      @clear-all="clearAll"
    />
    <div class="ontology-explorer__stage">
      <OntologyStudioGraphStage
        ref="stageRef"
        test-id="ontology-explorer-graph"
        :graph="visibleGraph"
        :highlight="highlight"
        :selected-node-id="selectedNodeId"
        :selected-edge-id="selectedEdgeId"
        :surface="surface"
        :graph-mode="graphMode"
        :search="search"
        :search-placeholder-key="'label.search-in-graph'"
        :settings="settings"
        :scope-key="scopeKey"
        :tree-index="treeIndex"
        :is-fetching="isFetching"
        :show-data-empty="graphMode === 'data' && !$slots.data"
        :search-no-hit="searchNoHit"
        :show-rail="showRailColumn"
        :empty-kind="emptyKind"
        @update:search="search = $event"
        @update:graph-mode="graphMode = $event"
        @select-node="emit('selectNode', $event)"
        @select-edge="emit('selectEdge', $event)"
        @node-dblclick="emit('nodeDblclick', $event)"
        @refresh="emit('refresh')"
      >
        <template #overlays>
          <div class="ontology-explorer__export">
            <Dropdown :trigger="['click']">
              <Button size="small" data-testid="ontology-export-graph">
                {{ t('label.export-graph') }} <DownOutlined />
              </Button>
              <template #overlay>
                <Menu>
                  <Menu.Item key="png" data-testid="ontology-export-png" @click="exportPng">{{ t('label.export-as-type', { type: t('label.png-uppercase') }) }}</Menu.Item>
                  <Menu.Item key="svg" data-testid="ontology-export-svg" @click="exportSvg">{{ t('label.export-as-type', { type: t('label.svg-uppercase') }) }}</Menu.Item>
                </Menu>
              </template>
            </Dropdown>
            <GraphSettingsPanel v-if="showSettings" :settings="settings" @settings-change="settings = $event" />
          </div>
          <slot name="canvas-overlays" />
        </template>
        <template v-if="$slots.data" #data>
          <slot name="data" />
        </template>
        <template #rail>
          <OntologyConceptDraftInspector
            v-if="selectedIsDraft && localConceptNode"
            :glossaries="glossaries"
            :is-lease-owned="Boolean(isEditMode)"
            :node="localConceptNode"
            @cancel="emit('conceptDraftClose')"
            @change="onDraftChange"
            @created="(concept) => emit('conceptCreated', concept)"
          />
          <slot name="rail" />
        </template>
      </OntologyStudioGraphStage>
    </div>
  </div>
</template>

<style scoped>
.ontology-explorer {
  display: flex;
  flex-direction: column;
  min-height: 0;
  height: 100%;
}
.ontology-explorer__stage {
  flex: 1 1 auto;
  min-height: 0;
}
.ontology-explorer__export {
  position: absolute;
  z-index: 8;
  top: 14px;
  right: 150px;
  display: flex;
  gap: 8px;
  align-items: center;
}
</style>
