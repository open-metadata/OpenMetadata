/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { flushPromises, mount } from '@vue/test-utils';
import Antd from 'ant-design-vue';
import { describe, expect, it, vi } from 'vitest';
import { createTestI18n } from '@/test/i18n';
import TaskPayloadSchemaFields from './TaskPayloadSchemaFields.vue';

vi.mock('@/utils/taskTags', () => ({
  searchClassificationTags: vi.fn().mockResolvedValue([]),
}));

describe('TaskPayloadSchemaFields', () => {
  it('omits hidden widgets and writes official tagsToAdd / tagsToRemove from the tagsTabs picker', async () => {
    const onChange = vi.fn();
    const wrapper = mount(TaskPayloadSchemaFields, {
      props: {
        payload: {
          currentTags: [{ tagFQN: 'Tier.Gold' }],
          tagsToAdd: [],
          tagsToRemove: [],
          operation: 'Replace',
        },
        schema: {
          type: 'object',
          properties: {
            tagsToAdd: { title: 'Tags' },
            operation: { title: 'Operation' },
            currentTags: { title: 'Current tags' },
          },
        },
        uiSchema: {
          tagsToAdd: { 'ui:widget': 'tagsTabs' },
          operation: { 'ui:widget': 'hidden' },
          currentTags: { 'ui:widget': 'hidden' },
        },
        'onUpdate:payload': undefined,
        onChange,
      },
      global: { plugins: [Antd, createTestI18n()] },
    });
    await flushPromises();
    expect(wrapper.get('[data-testid="task-payload-schema-fields"]').text()).toContain('Tags');
    expect(wrapper.get('[data-testid="task-payload-schema-fields"]').text()).not.toContain('Operation');
    expect(wrapper.get('[data-testid="current-tab"]').exists()).toBe(true);
    expect(wrapper.get('[data-testid="diff-tab"]').exists()).toBe(true);
    expect(wrapper.get('[data-testid="new-tab"]').exists()).toBe(true);

    const suggestion = wrapper.getComponent({ name: 'TagSuggestion' });
    suggestion.vm.$emit('change', [{ tagFQN: 'PII.Sensitive' }]);
    await flushPromises();
    expect(onChange).toHaveBeenCalledWith(
      expect.objectContaining({
        tagsToAdd: [{ tagFQN: 'PII.Sensitive' }],
        tagsToRemove: [{ tagFQN: 'Tier.Gold' }],
      }),
    );
  });
});
