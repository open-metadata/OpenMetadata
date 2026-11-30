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
import OntologyStudioHeader from './OntologyStudioHeader.vue';
import { computeModeTabs } from './studioModes';

describe('OntologyStudioHeader', () => {
  it('renders official mode tabs and emits modeChange', async () => {
    const wrapper = mount(OntologyStudioHeader, {
      props: {
        modes: computeModeTabs(true, false),
        mode: 'view',
      },
      global: { plugins: [createTestI18n()] },
    });

    expect(wrapper.find('[data-testid="ontology-studio-header"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="mode-tab-view"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="mode-tab-edit"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="mode-tab-query"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="mode-tab-ai"]').exists()).toBe(false);

    await wrapper.find('[data-testid="mode-tab-query"]').trigger('click');
    expect(wrapper.emitted('modeChange')?.[0]).toEqual(['query']);
  });
});
