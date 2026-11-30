/**
 * Copyright 2026 SmartMetadata authors.
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

import { mount } from '@vue/test-utils';
import Antd from 'ant-design-vue';
import { describe, expect, it, vi } from 'vitest';
import { createTestI18n } from '@/test/i18n';
import type { WorkflowFlowNode } from '@/types/governance';
import SchemaBasedNodeForm from './SchemaBasedNodeForm.vue';

/**
 * Official SchemaBasedNodeForm.test.tsx: the read-only fallback for
 * subtypes without a dedicated form. Name/description and every stored
 * config entry stay locked; Cancel reads Close; there is no Save.
 */

function node(overrides: Partial<WorkflowFlowNode['data']> = {}): WorkflowFlowNode {
  return {
    id: 'schema-node',
    type: 'automatedTask',
    position: { x: 0, y: 0 },
    data: {
      label: 'Fallback',
      displayName: 'Fallback node',
      description: 'A stored description',
      subType: 'runAppTask',
      config: {},
      ...overrides,
    },
  };
}

function mountForm(formNode: WorkflowFlowNode, onClose = vi.fn()) {
  return mount(SchemaBasedNodeForm, {
    global: {
      plugins: [Antd, createTestI18n()],
      stubs: {
        // MetadataFormSection needs the builder context; the official contract
        // for this fallback is lockFields=true, so the stub mirrors that lock
        // and surfaces the name/description the form already computed.
        MetadataFormSection: {
          props: ['name', 'description', 'lockFields'],
          template:
            '<div data-testid="metadata-form-section"><input data-testid="workflow-name-input" :value="name" :disabled="!!lockFields" /><textarea data-testid="workflow-description-input" :value="description" :disabled="!!lockFields"></textarea></div>',
        },
        FormActionButtons: {
          props: ['showSave', 'cancelLabel', 'onCancel'],
          template:
            '<div><button data-testid="schema-form-close" type="button" @click="onCancel">{{ cancelLabel }}</button><button v-if="showSave" data-testid="save-node-configuration-button">save</button></div>',
        },
      },
    },
    props: { node: formNode, onClose },
  });
}

describe('SchemaBasedNodeForm official read-only fallback', () => {
  it('renders node displayName and description', () => {
    const wrapper = mountForm(node());
    expect(wrapper.find('[data-testid="workflow-name-input"]').exists()).toBe(true);
    expect((wrapper.find('[data-testid="workflow-name-input"]').element as HTMLInputElement).value).toBe(
      'Fallback node',
    );
    expect(
      (wrapper.find('[data-testid="workflow-description-input"]').element as HTMLTextAreaElement).value,
    ).toBe('A stored description');
  });

  it('falls back to label when displayName is missing', () => {
    const wrapper = mountForm(node({ displayName: undefined }));
    expect((wrapper.find('[data-testid="workflow-name-input"]').element as HTMLInputElement).value).toBe(
      'Fallback',
    );
  });

  it('locks name and description even when the builder is in edit mode', () => {
    const wrapper = mountForm(node());
    expect((wrapper.find('[data-testid="workflow-name-input"]').element as HTMLInputElement).disabled).toBe(
      true,
    );
    expect(
      (wrapper.find('[data-testid="workflow-description-input"]').element as HTMLTextAreaElement).disabled,
    ).toBe(true);
  });

  it('renders a boolean config value as a disabled switch', () => {
    const wrapper = mountForm(
      node({
        config: { enabled: false },
        subType: 'unknownSubtype',
      }),
    );
    const sw = wrapper.find('.ant-switch');
    expect(sw.exists()).toBe(true);
    expect(sw.classes()).toContain('ant-switch-disabled');
    expect(sw.classes()).not.toContain('ant-switch-checked');
    expect(wrapper.text()).toContain('enabled');
  });

  it('renders an object config value as a disabled JSON textarea', () => {
    const wrapper = mountForm(
      node({
        config: { options: { retries: 2 } },
        subType: 'unknownSubtype',
      }),
    );
    const area = wrapper.findAll('textarea').find(
      (el) => (el.element as HTMLTextAreaElement).value.includes('retries'),
    );
    expect(area).toBeTruthy();
    expect((area!.element as HTMLTextAreaElement).disabled).toBe(true);
  });

  it('renders a string config value as a disabled input', () => {
    const wrapper = mountForm(
      node({
        config: { appName: 'Lineage' },
        subType: 'unknownSubtype',
      }),
    );
    const input = wrapper
      .findAll('input')
      .find((el) => (el.element as HTMLInputElement).value === 'Lineage');
    expect(input).toBeTruthy();
    expect((input!.element as HTMLInputElement).disabled).toBe(true);
  });

  it('renders only MetadataFormSection when config is empty', () => {
    const wrapper = mountForm(node({ config: {} }));
    expect(wrapper.find('[data-testid="metadata-form-section"]').exists()).toBe(true);
    expect(wrapper.findAll('.ant-switch')).toHaveLength(0);
  });

  it('renders Close and not Save, and Close calls onClose', async () => {
    const onClose = vi.fn();
    const wrapper = mountForm(node(), onClose);
    const close = wrapper.find('[data-testid="schema-form-close"]');
    expect(close.exists()).toBe(true);
    expect(close.text().toLowerCase()).toContain('close');
    expect(wrapper.find('[data-testid="save-node-configuration-button"]').exists()).toBe(false);
    await close.trigger('click');
    expect(onClose).toHaveBeenCalled();
  });
});
