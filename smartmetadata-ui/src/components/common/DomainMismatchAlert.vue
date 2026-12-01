<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
  Official DomainMismatchAlert: tells the viewer an opened entity sits
  outside the navbar domain; never hides the page. Switch uses the
  existing navbar domain switch + reload. Dismissal is remembered per
  entity id in localStorage.
-->
<script setup lang="ts">
import { computed, ref } from 'vue';
import { useI18n } from 'vue-i18n';
import { Alert, Button } from 'ant-design-vue';
import { useSwitchActiveDomain } from '@/composables/useSwitchActiveDomain';
import { useDomainStore } from '@/stores/domain';
import { DEFAULT_DOMAIN_VALUE, isOutsideSelectedDomain } from '@/utils/domainFilter';

const DISMISSED_KEY_PREFIX = 'domain-mismatch-dismissed:';

function isDismissed(entityId: string): boolean {
  try {
    return localStorage.getItem(DISMISSED_KEY_PREFIX + entityId) !== null;
  } catch {
    return false;
  }
}

function rememberDismissed(entityId: string): void {
  try {
    localStorage.setItem(DISMISSED_KEY_PREFIX + entityId, '1');
  } catch {
    // Storage unavailable (e.g. private window): the alert simply returns next visit.
  }
}

const props = defineProps<{
  entityId: string;
  domains?: Array<{
    id: string;
    name?: string;
    displayName?: string;
    fullyQualifiedName?: string;
    type?: string;
  }>;
}>();

const { t } = useI18n();
const domainStore = useDomainStore();
const switchActiveDomain = useSwitchActiveDomain();
const dismissedId = ref<string>();

const dismissed = computed(
  () => dismissedId.value === props.entityId || isDismissed(props.entityId),
);

const show = computed(
  () =>
    !dismissed.value &&
    isOutsideSelectedDomain(
      props.domains,
      domainStore.activeDomain?.fullyQualifiedName,
      DEFAULT_DOMAIN_VALUE,
    ),
);

const assetDomain = computed(() => props.domains?.[0]);

const title = computed(() =>
  t('message.asset-belongs-to-other-domain', {
    domain: assetDomain.value?.displayName || assetDomain.value?.name || '',
  }),
);

function onClose(): void {
  rememberDismissed(props.entityId);
  dismissedId.value = props.entityId;
}

async function onSwitch(): Promise<void> {
  if (assetDomain.value) {
    await switchActiveDomain(assetDomain.value);
  }
}
</script>

<template>
  <Alert
    v-if="show && domains"
    closable
    type="info"
    show-icon
    class="domain-mismatch-alert"
    data-testid="domain-mismatch-alert"
    :message="title"
    @close="onClose"
  >
    <template #action>
      <Button
        size="small"
        data-testid="domain-mismatch-switch"
        @click="onSwitch"
      >
        {{ t('label.switch-domain') }}
      </Button>
    </template>
  </Alert>
</template>

<style scoped>
.domain-mismatch-alert {
  margin-bottom: 12px;
}
</style>
