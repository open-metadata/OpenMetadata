/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { defineComponent, h } from 'vue';
import { flushPromises, mount } from '@vue/test-utils';
import Antd from 'ant-design-vue';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createTestI18n } from '@/test/i18n';
import type {
  WorkflowCheckChangeDescConditionPayload,
  WorkflowConditionFieldDefinition,
} from '@/types/governance';
import ConditionBuilder from './ConditionBuilder.vue';
import ConditionBuilderValueControl from './ConditionBuilderValueControl.vue';
import { mountWithBuilder } from '../testHarness';

async function mountBuilder(options: {
  value?: WorkflowCheckChangeDescConditionPayload | null;
  showCondition?: boolean;
} = {}) {
  const onChange = vi.fn();
  const Host = defineComponent({
    setup: () =>
      () =>
        h(ConditionBuilder, {
          value: options.value ?? {
            config: { condition: 'AND', rules: { name: ['svc'] } },
          },
          showCondition: options.showCondition ?? true,
          onChange,
        }),
  });
  const mounted = await mountWithBuilder(Host, {
    path: '/workflows/approve-glossary-term/workflow?mode=edit',
  });
  return { ...mounted, onChange };
}

describe('ConditionBuilder', () => {
  beforeEach(() => {
    localStorage.clear();
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    document.body.innerHTML = '';
    localStorage.clear();
  });

  it('renders rows from the payload', { timeout: 15000 }, async () => {
    const { wrapper } = await mountBuilder();
    expect(wrapper.find('[data-testid="condition-builder"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="condition-builder-row-0-field"]').exists()).toBe(
      true,
    );
    const value = wrapper.find('[data-testid="condition-builder-row-0-value"]');
    expect((value.element as HTMLInputElement).value).toBe('svc');
  });

  it('emits the new payload when a row value changes', { timeout: 15000 }, async () => {
    const { wrapper, onChange } = await mountBuilder();
    const value = wrapper.find('[data-testid="condition-builder-row-0-value"]');
    await value.setValue('orders');
    // setValue dispatches both input and change, so antd emits twice;
    // every emission carries the same new payload.
    expect(onChange).toHaveBeenCalled();
    for (const call of onChange.mock.calls) {
      expect(call[0]).toEqual({
        config: { condition: 'AND', rules: { name: ['orders'] } },
      });
    }
  });

  it('emits the new condition when the toggle changes', { timeout: 15000 }, async () => {
    const { wrapper, onChange } = await mountBuilder();
    await wrapper.find('[data-testid="condition-builder-condition-or"]').trigger('click');
    expect(onChange).toHaveBeenCalledTimes(1);
    expect(onChange.mock.calls[0][0]).toEqual({
      config: { condition: 'OR', rules: { name: ['svc'] } },
    });
  });

  it('adds an empty row', { timeout: 15000 }, async () => {
    const { wrapper } = await mountBuilder();
    await wrapper.find('[data-testid="condition-builder-add-row"]').trigger('click');
    expect(wrapper.find('[data-testid="condition-builder-row-1-field"]').exists()).toBe(
      true,
    );
  });

  it('removes a row', { timeout: 15000 }, async () => {
    const { wrapper, onChange } = await mountBuilder({
      value: {
        config: { condition: 'AND', rules: { name: ['svc'], tags: ['PII'] } },
      },
    });
    await wrapper
      .find('[data-testid="condition-builder-remove-row-1"]')
      .trigger('click');
    expect(onChange).toHaveBeenCalledTimes(1);
    expect(onChange.mock.calls[0][0]).toEqual({
      config: { condition: 'AND', rules: { name: ['svc'] } },
    });
  });

  it('starts with one blank row for an empty payload', { timeout: 15000 }, async () => {
    const { wrapper } = await mountBuilder({ value: null });
    expect(wrapper.find('[data-testid="condition-builder-row-0-field"]').exists()).toBe(
      true,
    );
    expect(wrapper.find('[data-testid="condition-builder-row-1-field"]').exists()).toBe(
      false,
    );
  });
});

describe('ConditionBuilder — official server-side tag search contract', () => {
  beforeEach(() => {
    localStorage.clear();
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    document.body.innerHTML = '';
    localStorage.clear();
  });

  function makeTagFieldDef(
    override: Partial<WorkflowConditionFieldDefinition> = {},
  ): WorkflowConditionFieldDefinition {
    return {
      value: 'tags',
      label: 'label.tag-plural',
      values: [],
      valueType: 'dropdown',
      fetchOptions: vi.fn().mockResolvedValue([
        { value: 'PII.Sensitive', label: 'PII.Sensitive' },
        { value: 'Tier.Tier1', label: 'Tier.Tier1' },
      ]),
      supportsSearch: true,
      ...override,
    };
  }

  async function mountSearchBuilder(options: {
    fieldDefinitions: WorkflowConditionFieldDefinition[];
    value?: WorkflowCheckChangeDescConditionPayload | null;
  }) {
    const onChange = vi.fn();
    const Host = defineComponent({
      setup: () =>
        () =>
          h(ConditionBuilder, {
            value: options.value ?? null,
            showCondition: false,
            fieldDefinitions: options.fieldDefinitions,
            onChange,
          }),
    });
    const mounted = await mountWithBuilder(Host, {
      path: '/workflows/approve-glossary-term/workflow?mode=edit',
    });
    return { ...mounted, onChange };
  }

  function valueSelect(
    wrapper: Awaited<ReturnType<typeof mountSearchBuilder>>['wrapper'],
  ) {
    const select = wrapper
      .findAllComponents({ name: 'ASelect' })
      .find((item) => item.attributes('data-testid') === 'condition-builder-row-0-value');
    expect(select).toBeDefined();
    return select!;
  }

  async function selectTagsField(
    wrapper: Awaited<ReturnType<typeof mountSearchBuilder>>['wrapper'],
  ) {
    const field = wrapper
      .findAllComponents({ name: 'ASelect' })
      .find((item) => item.attributes('data-testid') === 'condition-builder-row-0-field');
    expect(field).toBeDefined();
    await field!.vm.$emit('change', 'tags');
    await flushPromises();
  }

  it(
    'calls fetchOptions with empty string on mount to load initial options',
    { timeout: 15000 },
    async () => {
      const tagFieldDef = makeTagFieldDef();
      const { wrapper } = await mountSearchBuilder({ fieldDefinitions: [tagFieldDef] });
      await selectTagsField(wrapper);
      await flushPromises();
      expect(tagFieldDef.fetchOptions).toHaveBeenCalledWith('');
    },
  );

  it(
    'passes filterOption=()=>true to Autocomplete for fields with supportsSearch=true',
    { timeout: 15000 },
    async () => {
      const tagFieldDef = makeTagFieldDef({ supportsSearch: true });
      const { wrapper } = await mountSearchBuilder({
        fieldDefinitions: [tagFieldDef],
        value: { config: { condition: 'AND', rules: { tags: ['PII.Sensitive'] } } },
      });
      await flushPromises();
      const filterOption = valueSelect(wrapper).props('filterOption') as
        | (() => boolean)
        | undefined;
      expect(filterOption).toBeTypeOf('function');
      expect(filterOption?.()).toBe(true);
    },
  );

  it(
    'does NOT pass filterOption for fields with supportsSearch=false',
    { timeout: 15000 },
    async () => {
      const certFieldDef = makeTagFieldDef({
        value: 'certification',
        supportsSearch: false,
      });
      const { wrapper } = await mountSearchBuilder({
        fieldDefinitions: [certFieldDef],
        value: {
          config: { condition: 'AND', rules: { certification: ['Certification.Gold'] } },
        },
      });
      await flushPromises();
      expect(valueSelect(wrapper).props('filterOption')).toBeUndefined();
    },
  );
});

describe('ConditionBuilderValueControl — official fetchOptions/search contract', () => {
  beforeEach(() => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
  });

  afterEach(() => {
    vi.useRealTimers();
    document.body.innerHTML = '';
  });

  function makeTagFieldDef(
    override: Partial<WorkflowConditionFieldDefinition> = {},
  ): WorkflowConditionFieldDefinition {
    return {
      value: 'tags',
      label: 'label.tag-plural',
      values: [],
      valueType: 'dropdown',
      fetchOptions: vi.fn().mockResolvedValue([
        { value: 'PII.Sensitive', label: 'PII.Sensitive' },
        { value: 'Tier.Tier1', label: 'Tier.Tier1' },
      ]),
      supportsSearch: true,
      ...override,
    };
  }

  function mountControl(
    fieldDef: WorkflowConditionFieldDefinition,
    values: string[] = ['PII.Sensitive'],
  ) {
    return mount(ConditionBuilderValueControl, {
      global: { plugins: [Antd, createTestI18n()] },
      props: {
        dataTestid: 'condition-builder-row-0-value',
        placeholder: 'Select value',
        values,
        fieldDef,
      },
    });
  }

  function controlOnSearch(wrapper: ReturnType<typeof mountControl>) {
    const state = (
      wrapper.vm as unknown as {
        $: { setupState: { onSearch?: (search: string) => void } };
      }
    ).$.setupState;
    return state.onSearch;
  }

  function fetchCalls(fetchOptions: WorkflowConditionFieldDefinition['fetchOptions']) {
    return (fetchOptions as ReturnType<typeof vi.fn>).mock.calls;
  }

  it('passes onSearchChange to Autocomplete for fields with supportsSearch=true', async () => {
    const tagFieldDef = makeTagFieldDef({ supportsSearch: true });
    const wrapper = mountControl(tagFieldDef);
    await flushPromises();
    expect(controlOnSearch(wrapper)).toBeTypeOf('function');
  });

  it('calls fetchOptions with search text when user types (debounced)', async () => {
    const tagFieldDef = makeTagFieldDef({ supportsSearch: true });
    const wrapper = mountControl(tagFieldDef, []);
    await flushPromises();
    expect(tagFieldDef.fetchOptions).toHaveBeenCalledWith('');
    const callCountBeforeDebounce = fetchCalls(tagFieldDef.fetchOptions).length;
    controlOnSearch(wrapper)?.('PII');
    await flushPromises();
    expect(fetchCalls(tagFieldDef.fetchOptions).length).toBe(callCountBeforeDebounce);
    await vi.runAllTimersAsync();
    await flushPromises();
    const calls = fetchCalls(tagFieldDef.fetchOptions);
    expect(calls.length).toBeGreaterThan(callCountBeforeDebounce);
    expect(calls[calls.length - 1][0]).toBe('PII');
  });

  it('does NOT pass onSearchChange for fields with supportsSearch=false', async () => {
    const certFieldDef = makeTagFieldDef({
      value: 'certification',
      supportsSearch: false,
    });
    const wrapper = mountControl(certFieldDef, ['Certification.Gold']);
    await flushPromises();
    // Official Autocomplete does not receive onSearchChange when
    // supportsSearch is false, so a search event must not fetch. Do not
    // invoke the component's own onSearch helper — that function exists
    // either way; official gates it at the Autocomplete props.
    const before = fetchCalls(certFieldDef.fetchOptions).length;
    const select = wrapper.findComponent({ name: 'ASelect' });
    expect(select.exists()).toBe(true);
    await select.vm.$emit('search', 'Gold');
    await vi.runAllTimersAsync();
    await flushPromises();
    expect(fetchCalls(certFieldDef.fetchOptions).length).toBe(before);
  });

  it('does NOT re-load full list when a search returns zero results', async () => {
    const tagFieldDef = makeTagFieldDef({
      fetchOptions: vi.fn().mockResolvedValue([]),
    });
    const wrapper = mountControl(tagFieldDef, []);
    await flushPromises();
    const callsAfterMount = fetchCalls(tagFieldDef.fetchOptions).length;
    controlOnSearch(wrapper)?.('nonexistent-tag-xyz');
    await vi.runAllTimersAsync();
    await flushPromises();
    const callsAfterSearch = fetchCalls(tagFieldDef.fetchOptions).length;
    expect(callsAfterSearch).toBe(callsAfterMount + 1);
    await vi.runAllTimersAsync();
    await flushPromises();
    expect(fetchCalls(tagFieldDef.fetchOptions).length).toBe(callsAfterSearch);
  });
});
