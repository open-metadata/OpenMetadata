<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
/**
 * Official useGlossaryCreateDrawer + AddGlossary form fields, rendered
 * through SmDrawer. Width is official GLOSSARY_FORM_DRAWER_WIDTH (40vw).
 * Escape / mask-click do not close (official closeOnEscape: false).
 * Success emits `created` with the new FQN and leaves navigation to the
 * host page; failure toasts and keeps the drawer open.
 */
import { reactive, ref, watch } from 'vue';
import { useI18n } from 'vue-i18n';
import { Checkbox, Form, Input, Select, message } from 'ant-design-vue';
import SmDrawer from '@/components/shared/SmDrawer.vue';
import UserTeamPicker from '@/components/governance/workflowBuilder/forms/UserTeamPicker.vue';
import { createGlossary } from '@/api/glossaries';
import { requiredField } from '@/features/crud/formRules';
import { loadGovernanceCatalog, type GovernanceCatalog } from '@/governance/catalogOptions';
import { useAuthStore } from '@/stores/auth';
import { useDomainStore } from '@/stores/domain';
import type { CreateGlossaryRequest } from '@/types/governance';
import type { EntityRef, TagRef } from '@/types/api';

const props = defineProps<{ open: boolean }>();
const emit = defineEmits<{
  'update:open': [open: boolean];
  created: [fqn: string];
}>();

const { t } = useI18n();
const auth = useAuthStore();
const domainStore = useDomainStore();
const creating = ref(false);
const catalog = ref<GovernanceCatalog>({ owners: [], tags: [], domains: [] });

interface FormState {
  name: string;
  displayName: string;
  description: string;
  mutuallyExclusive: boolean;
  reviewers: EntityRef[];
  tagFqns: string[];
  domainFqns: string[];
}

function emptyForm(): FormState {
  const active = domainStore.activeDomain;
  const domainFqn = active?.fullyQualifiedName || active?.name;
  return {
    name: '',
    displayName: '',
    description: '',
    mutuallyExclusive: false,
    reviewers: [],
    tagFqns: [],
    domainFqns: domainFqn ? [domainFqn] : [],
  };
}

const form = reactive<FormState>(emptyForm());

function resetForm(): void {
  Object.assign(form, emptyForm());
}

watch(
  () => props.open,
  (open) => {
    if (open) {
      resetForm();
      void loadGovernanceCatalog()
        .then((loaded) => {
          catalog.value = loaded;
        })
        .catch(() => undefined);
    }
  },
);

function toCreateBody(): CreateGlossaryRequest {
  const tags: TagRef[] = form.tagFqns.map((tagFQN) => ({
    tagFQN,
    name: tagFQN,
    source: 'Classification',
    labelType: 'Manual',
    state: 'Confirmed',
  }));
  const currentUserId = auth.user?.id;
  return {
    name: form.name.trim(),
    description: form.description.trim(),
    displayName: form.displayName.trim() || undefined,
    mutuallyExclusive: form.mutuallyExclusive,
    reviewers: form.reviewers,
    owners: currentUserId ? [{ id: currentUserId, type: 'user' }] : undefined,
    tags,
    domains: form.domainFqns.length ? form.domainFqns : undefined,
  };
}

async function onSubmit(): Promise<void> {
  if (!form.name.trim() || !form.description.trim()) {
    return;
  }
  creating.value = true;
  try {
    const created = await createGlossary(toCreateBody());
    const fqn = created.fullyQualifiedName || created.name;
    message.success(t('governance.glossaries.created', { name: created.displayName || created.name }));
    emit('update:open', false);
    if (fqn) {
      emit('created', fqn);
    }
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('crud.createFailed'));
  } finally {
    creating.value = false;
  }
}

function onCancel(): void {
  emit('update:open', false);
}
</script>

<template>
  <SmDrawer
    :open="open"
    width-key="glossaryCreate"
    :title="t('label.add-entity', { entity: t('label.glossary') })"
    :ok-text="t('label.save')"
    :cancel-text="t('crud.cancel')"
    :confirm-loading="creating"
    :ok-disabled="!form.name.trim() || !form.description.trim()"
    test-id="add-glossary-drawer"
    ok-test-id="save-glossary"
    cancel-test-id="cancel-glossary"
    :mask-closable="false"
    :keyboard="false"
    @ok="onSubmit"
    @cancel="onCancel"
  >
    <Form layout="vertical" data-testid="add-glossary-form">
      <Form.Item :label="t('crud.name')" :rules="requiredField(t, t('crud.name'))" required>
        <Input v-model:value="form.name" data-testid="create-glossary-name" />
      </Form.Item>
      <Form.Item :label="t('crud.displayName')" :extra="t('crud.displayNameHelp')">
        <Input v-model:value="form.displayName" data-testid="create-glossary-display-name" />
      </Form.Item>
      <Form.Item :label="t('crud.description')" required>
        <Input.TextArea v-model:value="form.description" data-testid="create-glossary-description" :rows="4" />
      </Form.Item>
      <Form.Item :label="t('governance.glossaries.railTags')">
        <Select
          v-model:value="form.tagFqns"
          mode="multiple"
          allow-clear
          data-testid="create-glossary-tags"
          :options="catalog.tags.map((tag) => ({ value: tag.tagFQN || tag.name, label: tag.name || tag.tagFQN }))"
          :placeholder="t('governance.glossaries.noTags')"
        />
      </Form.Item>
      <Form.Item :label="t('governance.glossaries.railReviewers')">
        <UserTeamPicker v-model="form.reviewers" test-id="create-glossary-reviewers" />
      </Form.Item>
      <Form.Item :label="t('governance.glossaries.railDomain')">
        <Select
          v-model:value="form.domainFqns"
          mode="multiple"
          allow-clear
          data-testid="create-glossary-domains"
          :options="catalog.domains.map((domain) => ({
            value: domain.fullyQualifiedName || domain.name,
            label: domain.displayName || domain.name,
          }))"
        />
      </Form.Item>
      <Form.Item>
        <Checkbox v-model:checked="form.mutuallyExclusive" data-testid="create-glossary-mutually-exclusive">
          {{ t('governance.glossaries.exclusiveHint') }}
        </Checkbox>
      </Form.Item>
    </Form>
  </SmDrawer>
</template>
