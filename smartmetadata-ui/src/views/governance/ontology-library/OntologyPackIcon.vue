<script setup lang="ts">
import { computed } from 'vue';
import type { OntologyPack } from '@/types/ontology';
import { PACK_PRESENTATION } from '@/features/ontology/ontologyLibraryCatalogue.constants';

const props = defineProps<{ pack: OntologyPack }>();

const presentation = computed(() => (props.pack.id ? PACK_PRESENTATION[props.pack.id] : undefined));
const mark = computed(() => presentation.value?.mark ?? props.pack.abbreviation ?? '');
const iconClass = computed(() => presentation.value?.iconClass ?? '');
</script>

<template>
  <span
    class="ontology-pack-icon"
    :class="iconClass"
    :data-testid="`ontology-pack-abbreviation-${pack.id}`"
  >
    {{ mark }}
  </span>
</template>
