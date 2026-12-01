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
import {
  getClassificationVersionPath,
  getDataProductVersionPath,
  getDomainVersionPath,
  getGlossaryTermVersionPath,
  getGlossaryVersionPath,
  getGovernanceDetailPath,
  getGovernanceVersionPath,
  getTagVersionPath,
  getTestCaseVersionPath,
} from './versionPaths';

describe('versionPaths', () => {
  it('builds the official :version paths for each governance kind and test cases', () => {
    expect(getDomainVersionPath('d1', '0.2')).toBe('/domain/d1/versions/0.2');
    // Official getVersionPath(EntityType.DATA_PRODUCT, fqn, version[, tab])
    expect(getDataProductVersionPath('finance.dp1', '0.2')).toBe(
      '/dataProduct/finance.dp1/versions/0.2',
    );
    expect(getDataProductVersionPath('finance.dp1', '0.2', 'assets')).toBe(
      '/dataProduct/finance.dp1/versions/0.2/assets',
    );
    expect(getDataProductVersionPath('svc/prod.dp', '1.0')).toBe(
      '/dataProduct/svc%2Fprod.dp/versions/1.0',
    );
    expect(getGlossaryVersionPath('g1', '1.0')).toBe('/glossary/g1/versions/1.0');
    expect(getGlossaryTermVersionPath('t1', '0.3')).toBe('/glossary-term/t1/versions/0.3');
    expect(getGlossaryTermVersionPath('t1', '0.3', 'overview')).toBe(
      '/glossary-term/t1/versions/0.3/overview',
    );
    expect(getClassificationVersionPath('PII', '0.1')).toBe('/tags/PII/versions/0.1');
    expect(getGovernanceVersionPath('classification', 'PII', '0.1')).toBe(
      '/tags/PII/versions/0.1',
    );
    // Leftover tag version path only: official TagPage has no versions route.
    expect(getTagVersionPath('t1', '0.1')).toBe('/governance/tags/t1/versions/0.1');
    expect(getGovernanceVersionPath('tag', 't1', '0.1')).toBe('/governance/tags/t1/versions/0.1');
    expect(getGovernanceDetailPath('tag', 't1')).toBe('/governance/tags/t1');
    expect(getTestCaseVersionPath('tc1', '0.2')).toBe('/quality/test-cases/tc1/versions/0.2');
    expect(getTestCaseVersionPath('tc1', '0.2', 'results')).toBe(
      '/quality/test-cases/tc1/versions/0.2/results',
    );
  });

  it('dispatches by kind and builds matching detail back-links', () => {
    expect(getGovernanceVersionPath('domain', 'd1', '0.2')).toBe('/domain/d1/versions/0.2');
    expect(getGovernanceVersionPath('dataProduct', 'finance.dp1', '0.2')).toBe(
      '/dataProduct/finance.dp1/versions/0.2',
    );
    expect(getGovernanceVersionPath('dataProduct', 'finance.dp1', '0.2', 'assets')).toBe(
      '/dataProduct/finance.dp1/versions/0.2/assets',
    );
    expect(getGovernanceVersionPath('testCase', 'tc1', '0.2')).toBe(
      '/quality/test-cases/tc1/versions/0.2',
    );
    expect(getGovernanceDetailPath('glossary', 'g1')).toBe('/governance/glossaries/g1');
    expect(getGovernanceDetailPath('term', 't1')).toBe('/governance/terms/t1');
    expect(getGovernanceDetailPath('classification', 'c1')).toBe('/governance/classifications/c1');
    // B-9 #3: the domain back link carries the FQN the version page
    // resolved (the detail route is :fqn-addressed); the version path
    // itself stays id-based (see the :version test above).
    expect(getGovernanceDetailPath('domain', 'Finance')).toBe('/domain/Finance');
    expect(getGovernanceDetailPath('domain', 'Sales.East')).toBe('/domain/Sales.East');
    // Official getDataProductDetailsPath back-link from the version page
    expect(getGovernanceDetailPath('dataProduct', 'finance.dp1')).toBe(
      '/dataProduct/finance.dp1',
    );
  });
});
