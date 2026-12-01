<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
  Official GlossaryTerm icon (openmetadata-ui-core-components icons/GlossaryTerm).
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
    class="glossary-term-icon"
    :height="size"
    :width="size"
    stroke="currentColor"
    stroke-linecap="round"
    stroke-linejoin="round"
    viewBox="0 0 20 20"
  >
    <path d="M3.777 15.777A2.22 2.22 0 0 1 6 13.555h10.222" stroke="currentColor" stroke-width="1.3" />
    <path
      d="M6 2h8.222a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H6a2.22 2.22 0 0 1-2.223-2.222V4.222A2.22 2.22 0 0 1 6 2m1.777 4h5.334"
      stroke="currentColor"
      stroke-width="1.3"
    />
  </svg>
</template>

<style scoped>
.glossary-term-icon {
  color: var(--sm-text-quaternary, rgba(0, 0, 0, 0.45));
  flex-shrink: 0;
  vertical-align: middle;
}
</style>
