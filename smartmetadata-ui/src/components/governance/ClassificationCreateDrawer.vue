<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
/**
 * Official ClassificationFormDrawer + TagsForm (isClassification)
 * fields, rendered through SmDrawer. Width is official 40%.
 * Create fields: name, displayName, description, mutuallyExclusive,
 * owners, domains (createClassification.json / TagsForm.tsx).
 * Auto-classification and icon/color are tag-or-Collate only and are
 * not invented here. Success emits `created` with the new FQN.
 */
import { reactive, ref, watch } from 'vue';
import { useI18n } from 'vue-i18n';
import { Checkbox, Form, Input, Select, message } from 'ant-design-vue';
import SmDrawer from '@/components/shared/SmDrawer.vue';
import UserTeamPicker from '@/components/governance/workflowBuilder/forms/UserTeamPicker.vue';
import { createClassification } from '@/api/classifications';
import { requiredField } from '@/features/crud/formRules';
import { loadGovernanceCatalog, type GovernanceCatalog } from '@/governance/catalogOptions';
import { useDomainStore } from '@/stores/domain';
import type { CreateClassificationRequest } from '@/types/governance';
import type { EntityRef } from '@/types/api';

const props = defineProps<{ open: boolean }>();
const emit = defineEmits<{
  'update:open': [open: boolean];
  created: [fqn: string];
}>();

const { t } = useI18n();
const domainStore = useDomainStore();
const creating = ref(false);
const catalog = ref<GovernanceCatalog>({ owners: [], tags: [], domains: [] });

interface FormState {
  name: string;
  displayName: string;
  description: string;
  mutuallyExclusive: boolean;
  owners: EntityRef[];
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
    owners: [],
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

function toCreateBody(): CreateClassificationRequest {
  return {
    name: form.name.trim(),
    description: form.description.trim(),
    displayName: form.displayName.trim() || undefined,
    mutuallyExclusive: form.mutuallyExclusive,
    owners: form.owners.length ? form.owners : undefined,
    domains: form.domainFqns.length ? form.domainFqns : undefined,
  };
}

async function onSubmit(): Promise<void> {
  if (!form.name.trim() || !form.description.trim()) {
    return;
  }
  creating.value = true;
  try {
    const created = await createClassification(toCreateBody());
    const fqn = created.fullyQualifiedName || created.name;
    message.success(t('governance.classifications.created', { name: created.displayName || created.name }));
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
    width-key="classificationCreate"
    :title="t('label.adding-new-classification')"
    :ok-text="t('label.save')"
    :cancel-text="t('crud.cancel')"
    :confirm-loading="creating"
    :ok-disabled="!form.name.trim() || !form.description.trim()"
    test-id="classification-form-drawer"
    ok-test-id="save-button"
    cancel-test-id="cancel-button"
    @ok="onSubmit"
    @cancel="onCancel"
  >
    <Form layout="vertical" data-testid="tags-form">
      <Form.Item :label="t('crud.name')" :rules="requiredField(t, t('crud.name'))" required>
        <Input v-model:value="form.name" data-testid="create-classification-name" />
      </Form.Item>
      <Form.Item :label="t('crud.displayName')" :extra="t('crud.displayNameHelp')">
        <Input v-model:value="form.displayName" data-testid="create-classification-display-name" />
      </Form.Item>
      <Form.Item :label="t('crud.description')" required>
        <Input.TextArea v-model:value="form.description" data-testid="create-classification-description" :rows="4" />
      </Form.Item>
      <Form.Item>
        <Checkbox v-model:checked="form.mutuallyExclusive" data-testid="mutually-exclusive-button">
          {{ t('label.mutually-exclusive') }}
        </Checkbox>
      </Form.Item>
      <Form.Item :label="t('label.owner-plural')">
        <UserTeamPicker v-model="form.owners" test-id="create-classification-owners" />
      </Form.Item>
      <Form.Item :label="t('label.domain-plural')">
        <Select
          v-model:value="form.domainFqns"
          mode="multiple"
          allow-clear
          data-testid="create-classification-domains"
          :options="catalog.domains.map((domain) => ({
            value: domain.fullyQualifiedName || domain.name,
            label: domain.displayName || domain.name,
          }))"
        />
      </Form.Item>
    </Form>
  </SmDrawer>
</template>
