<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<!--
  Vue port of official ManageButton / ManageMenu used by GlossaryHeader,
  ClassificationDetails, and TagPage. The caller supplies the official
  item set already filtered by official permission gates. An empty menu
  renders no button. The panel is in-flow (no overlay teleport) so
  official item testids stay in the component tree.
-->
<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue';
import { useI18n } from 'vue-i18n';
import { Button } from 'ant-design-vue';
import { DownOutlined } from '@ant-design/icons-vue';

export interface GovernanceManageMenuItem {
  key: string;
  id: string;
  name: string;
  description?: string;
  danger?: boolean;
  onClick: () => void;
}

const props = defineProps<{
  items: GovernanceManageMenuItem[];
  entityLabel: string;
}>();

const { t } = useI18n();
const menuOpen = ref(false);
const rootEl = ref<HTMLElement | null>(null);

const visibleItems = computed(() => props.items);

function toggleMenu(): void {
  menuOpen.value = !menuOpen.value;
}

function handleMenuItemClick(item: GovernanceManageMenuItem): void {
  menuOpen.value = false;
  item.onClick();
}

function onDocumentClick(event: MouseEvent): void {
  const target = event.target as Node | null;
  if (menuOpen.value && rootEl.value && target && !rootEl.value.contains(target)) {
    menuOpen.value = false;
  }
}

onMounted(() => {
  document.addEventListener('click', onDocumentClick);
});
onUnmounted(() => {
  document.removeEventListener('click', onDocumentClick);
});
</script>

<template>
  <div v-if="visibleItems.length > 0" ref="rootEl" class="governance-manage-menu-root">
    <Button data-testid="manage-button" @click.stop="toggleMenu">
      {{ t('label.manage-entity', { entity: entityLabel }) }}
      <DownOutlined />
    </Button>
    <div
      v-if="menuOpen"
      class="governance-manage-menu"
      data-testid="manage-button-dropdown"
    >
      <button
        v-for="item in visibleItems"
        :key="item.key"
        type="button"
        class="governance-manage-menu__item"
        :class="{ 'governance-manage-menu__item--danger': item.danger }"
        :data-testid="item.id"
        @click.stop="handleMenuItemClick(item)"
      >
        <span class="governance-manage-menu__name">{{ item.name }}</span>
        <span v-if="item.description" class="governance-manage-menu__description">
          {{ item.description }}
        </span>
      </button>
    </div>
  </div>
</template>

<style scoped>
.governance-manage-menu-root {
  position: relative;
  display: inline-block;
}
.governance-manage-menu {
  position: absolute;
  right: 0;
  top: calc(100% + 4px);
  z-index: 20;
  min-width: 280px;
  padding: 4px;
  background: var(--sm-bg-container);
  border: 1px solid var(--sm-border-secondary);
  border-radius: 8px;
  box-shadow: var(--sm-shadow-overlay);
}
.governance-manage-menu__item {
  display: flex;
  flex-direction: column;
  gap: 2px;
  width: 100%;
  padding: 8px 12px;
  border: 0;
  background: transparent;
  text-align: left;
  cursor: pointer;
  border-radius: 6px;
}
.governance-manage-menu__item:hover {
  background: var(--sm-row-hover-bg);
}
.governance-manage-menu__item--danger .governance-manage-menu__name {
  color: var(--sm-color-error);
}
.governance-manage-menu__name {
  font-weight: 600;
  color: var(--sm-text-primary);
}
.governance-manage-menu__description {
  font-size: 12px;
  color: var(--sm-text-secondary);
}
</style>
