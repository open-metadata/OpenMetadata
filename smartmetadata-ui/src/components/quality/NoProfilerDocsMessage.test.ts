/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0.
 */
import { mount } from '@vue/test-utils';
import { describe, expect, it } from 'vitest';
import { createTestI18n } from '@/test/i18n';
import NoProfilerDocsMessage from './NoProfilerDocsMessage.vue';

const PROFILER_WORKFLOW_DOCS =
  'https://docs.open-metadata.org/latest/how-to-guides/data-quality-observability/profiler/workflow';

describe('NoProfilerDocsMessage', () => {
  it('renders the official English link text "here", not an empty or literal <0> tag', () => {
    const wrapper = mount(NoProfilerDocsMessage, {
      global: { plugins: [createTestI18n('en-US')] },
    });
    const link = wrapper.find('[data-testid="no-profiler-docs-link"]');
    expect(link.exists()).toBe(true);
    expect(link.text()).toBe('here');
    expect(link.attributes('href')).toBe(PROFILER_WORKFLOW_DOCS);
    expect(wrapper.text()).toContain('Visit our documentation for setup steps here');
    expect(wrapper.text()).not.toContain('<0>');
    expect(wrapper.text()).not.toContain('</0>');
  });

  it('renders the official Chinese link text "这里"', () => {
    const wrapper = mount(NoProfilerDocsMessage, {
      global: { plugins: [createTestI18n('zh-CN')] },
    });
    const link = wrapper.find('[data-testid="no-profiler-docs-link"]');
    expect(link.exists()).toBe(true);
    expect(link.text()).toBe('这里');
    expect(link.attributes('href')).toBe(PROFILER_WORKFLOW_DOCS);
    expect(wrapper.text()).not.toContain('<0>');
    expect(wrapper.text()).not.toContain('</0>');
  });
});
