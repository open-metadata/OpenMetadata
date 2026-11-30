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
import TagsDiffView from './TagsDiffView.vue';

describe('TagsDiffView', () => {
  it('shows added and removed tags by tagFQN without a diff package', () => {
    const wrapper = mount(TagsDiffView, {
      props: {
        currentTags: [{ tagFQN: 'PII.Sensitive' }, { tagFQN: 'Tier.Gold' }],
        suggestedTags: [{ tagFQN: 'PII.Sensitive' }, { tagFQN: 'PII.None' }],
      },
    });
    expect(wrapper.get('[data-testid="removed-tag"]').text()).toBe('Tier.Gold');
    expect(wrapper.get('[data-testid="added-tag"]').text()).toBe('PII.None');
  });
});
