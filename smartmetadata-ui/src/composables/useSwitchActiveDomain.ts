/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

import { useRouter } from 'vue-router';
import { useDomainStore } from '@/stores/domain';

/**
 * Official useSwitchActiveDomain: persist the navbar domain via the
 * existing domain store, then reload so the server applies the new
 * scope. A failed switch leaves the selection untouched and does not
 * reload.
 */
export function useSwitchActiveDomain() {
  const router = useRouter();
  const domainStore = useDomainStore();

  return async (domain?: { id: string } | null): Promise<void> => {
    const switched = await domainStore.switchDomain(domain?.id ?? null);
    if (switched) {
      router.go(0);
    }
  };
}
