/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

/** Official DEFAULT_DOMAIN_VALUE (`constants/constants`). */
export const DEFAULT_DOMAIN_VALUE = 'All Domains';

/**
 * Official isOutsideSelectedDomain (DomainFilterUtils.ts): true when the
 * entity's domains are outside the navbar selection. All Domains, a
 * missing domain list, or a match / sub-domain of the selection are
 * inside (false).
 */
export function isOutsideSelectedDomain(
  domains: Array<{ fullyQualifiedName?: string }> | undefined,
  activeDomainFqn: string | null | undefined,
  allDomainsValue: string = DEFAULT_DOMAIN_VALUE,
): boolean {
  const selected = activeDomainFqn ?? allDomainsValue;
  if (selected === allDomainsValue || !domains?.length) {
    return false;
  }

  return !domains.some(
    ({ fullyQualifiedName }) =>
      fullyQualifiedName === selected ||
      fullyQualifiedName?.startsWith(`${selected}.`),
  );
}
