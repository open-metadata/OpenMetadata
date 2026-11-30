/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { type Ref, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { officialTabFromParam } from '@/composables/glossaryTabs';
import {
  isOfficialTagRouteName,
  TAG_TAB_ALIASES,
  TagTabs,
} from '@/composables/classificationTabs';

/**
 * Keeps a tag entity tab in sync with official `/tag/:fqn/:tab`
 * (and subtab) URL segments. Leftover product id routes without a
 * tab param keep the tab in component state only.
 */
export function useOfficialTagTab(): { activeTab: Ref<string> } {
  const route = useRoute();
  const router = useRouter();
  const defaultTab = TagTabs.OVERVIEW;
  const activeTab = ref(officialTabFromParam(route.params.tab, TAG_TAB_ALIASES, defaultTab));

  watch(
    () => [route.params.tab, route.params.fqn, route.name] as const,
    () => {
      if (!isOfficialTagRouteName(route.name)) {
        return;
      }
      const next = officialTabFromParam(route.params.tab, TAG_TAB_ALIASES, defaultTab);
      if (next !== activeTab.value) {
        activeTab.value = next;
      }
    },
  );

  watch(activeTab, (tab) => {
    if (!isOfficialTagRouteName(route.name)) {
      return;
    }
    const fqn = route.params.fqn;
    if (typeof fqn !== 'string' || !fqn) {
      return;
    }
    const current = officialTabFromParam(route.params.tab, TAG_TAB_ALIASES, defaultTab);
    if (current === tab) {
      return;
    }
    void router.replace({
      name: 'tag-official-tab',
      params: { fqn, tab },
    });
  });

  return { activeTab };
}
