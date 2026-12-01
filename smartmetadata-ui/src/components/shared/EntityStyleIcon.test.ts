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
import EntityStyleIcon from './EntityStyleIcon.vue';

describe('EntityStyleIcon', () => {
  it('renders the fallback when iconValue is missing', () => {
    const wrapper = mount(EntityStyleIcon, {
      slots: { default: '<span data-testid="fallback">fb</span>' },
    });
    expect(wrapper.find('[data-testid="fallback"]').exists()).toBe(true);
    expect(wrapper.find('img').exists()).toBe(false);
  });

  it('renders an image for an http icon URL', () => {
    const wrapper = mount(EntityStyleIcon, {
      props: { iconValue: 'https://example.com/icon.png', size: 36 },
      slots: { default: '<span data-testid="fallback">fb</span>' },
    });
    expect(wrapper.find('img').attributes('src')).toBe('https://example.com/icon.png');
    expect(wrapper.find('[data-testid="fallback"]').exists()).toBe(false);
  });

  it('falls back when the image fails to load', async () => {
    const wrapper = mount(EntityStyleIcon, {
      props: { iconValue: 'https://example.com/missing.png' },
      slots: { default: '<span data-testid="fallback">fb</span>' },
    });
    await wrapper.find('img').trigger('error');
    expect(wrapper.find('[data-testid="fallback"]').exists()).toBe(true);
    expect(wrapper.find('img').exists()).toBe(false);
  });
});
