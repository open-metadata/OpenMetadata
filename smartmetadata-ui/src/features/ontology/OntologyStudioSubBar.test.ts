/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { mount } from '@vue/test-utils';
import { describe, expect, it } from 'vitest';
import { createTestI18n } from '@/test/i18n';
import OntologyStudioSubBar from './OntologyStudioSubBar.vue';

const surfaces = [
  { id: 'graph', label: 'Graph' },
  { id: 'tree', label: 'Tree' },
];

describe('OntologyStudioSubBar', () => {
  it('shows the official caption and surface tabs in classic mode', async () => {
    const wrapper = mount(OntologyStudioSubBar, {
      props: { caption: 'Explore', surface: 'graph', surfaces },
      slots: {
        trailing: '<span data-testid="subbar-stats">3 concepts</span>',
        default: '<input aria-label="Find a term" data-testid="subbar-search" />',
      },
      global: { plugins: [createTestI18n()] },
    });

    expect(wrapper.get('[data-testid="ontology-studio-subbar"]').text()).toContain('Explore');
    expect(wrapper.get('[data-testid="submode-tab-graph"]').attributes('aria-selected')).toBe('true');
    expect(wrapper.get('[data-testid="subbar-search"]').exists()).toBe(true);
    expect(wrapper.get('[data-testid="subbar-stats"]').exists()).toBe(true);

    await wrapper.get('[data-testid="submode-tab-tree"]').trigger('click');
    expect(wrapper.emitted('surface-change')?.[0]).toEqual(['tree']);
    wrapper.unmount();
  });
});
