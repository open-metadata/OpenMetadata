<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
  Official EntityStyleIcon (@openmetadata/ui-core-components/icon):
  render style.iconURL when it is an image; otherwise the fallback slot.
  Load / decode failures also fall back.
-->
<script setup lang="ts">
import { computed, ref, watch } from 'vue';

const props = withDefaults(
  defineProps<{
    iconValue?: string;
    size?: number;
    alt?: string;
  }>(),
  { size: 36, alt: 'icon' },
);

type LoadState = 'loading' | 'loaded' | 'error';
const loadState = ref<LoadState>('loading');

watch(
  () => props.iconValue,
  () => {
    loadState.value = 'loading';
  },
);

function isImageUrl(value: string): boolean {
  return /^(https?:|data:|blob:|\/)/i.test(value) || /\.(png|jpe?g|gif|svg|webp|ico)(\?.*)?$/i.test(value);
}

const showImage = computed(
  () => Boolean(props.iconValue) && isImageUrl(props.iconValue as string) && loadState.value !== 'error',
);

function onLoad(): void {
  loadState.value = 'loaded';
}

function onError(): void {
  loadState.value = 'error';
}
</script>

<template>
  <img
    v-if="showImage"
    class="entity-style-icon"
    :src="iconValue"
    :alt="alt"
    :width="size"
    :height="size"
    @load="onLoad"
    @error="onError"
  >
  <slot v-else />
</template>

<style scoped>
.entity-style-icon {
  display: block;
  object-fit: contain;
  vertical-align: middle;
  flex-shrink: 0;
}
</style>
