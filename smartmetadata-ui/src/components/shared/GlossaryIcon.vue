<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
  Official Glossary icon (openmetadata-ui-core-components icons/Glossary).
-->
<script setup lang="ts">
withDefaults(
  defineProps<{
    size?: number;
  }>(),
  { size: 20 },
);
</script>

<template>
  <svg
    aria-hidden="true"
    fill="none"
    class="glossary-icon"
    :height="size"
    :width="size"
    stroke="currentColor"
    stroke-linecap="round"
    stroke-linejoin="round"
    viewBox="0 0 20 20"
  >
    <rect height="16" rx="3" stroke="currentColor" stroke-width="1.3" width="12" x="4" y="2" />
    <path
      d="M13.174 9.489a.5.5 0 0 1-.854.353l-.88-.88a.5.5 0 0 0-.707 0l-.88.88A.5.5 0 0 1 9 9.49V2.696A.696.696 0 0 1 9.696 2h2.782a.696.696 0 0 1 .696.696z"
      stroke="currentColor"
      stroke-width="1.3"
    />
  </svg>
</template>

<style scoped>
.glossary-icon {
  color: var(--sm-text-quaternary, rgba(0, 0, 0, 0.45));
  flex-shrink: 0;
  vertical-align: middle;
}
</style>
