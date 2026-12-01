/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { describe, expect, it } from 'vitest';
import { DEFAULT_DOMAIN_VALUE, isOutsideSelectedDomain } from './domainFilter';

describe('isOutsideSelectedDomain', () => {
  const ALL = DEFAULT_DOMAIN_VALUE;
  const ref = (fqn: string) => ({
    id: fqn,
    type: 'domain',
    fullyQualifiedName: fqn,
  });

  it('is outside when no domain matches the selection', () => {
    expect(isOutsideSelectedDomain([ref('Marketing')], 'Sales', ALL)).toBe(true);
  });

  it('treats the selected domain and its sub-domains as inside', () => {
    expect(isOutsideSelectedDomain([ref('Sales')], 'Sales', ALL)).toBe(false);
    expect(isOutsideSelectedDomain([ref('Sales.EMEA')], 'Sales', ALL)).toBe(false);
  });

  it('does not treat a name sharing the prefix as a sub-domain', () => {
    expect(isOutsideSelectedDomain([ref('SalesOps')], 'Sales', ALL)).toBe(true);
  });

  it('is never outside for All Domains or an entity without a domain', () => {
    expect(isOutsideSelectedDomain([ref('Marketing')], ALL, ALL)).toBe(false);
    expect(isOutsideSelectedDomain([], 'Sales', ALL)).toBe(false);
    expect(isOutsideSelectedDomain(undefined, 'Sales', ALL)).toBe(false);
    expect(isOutsideSelectedDomain([ref('Marketing')], null, ALL)).toBe(false);
  });
});
