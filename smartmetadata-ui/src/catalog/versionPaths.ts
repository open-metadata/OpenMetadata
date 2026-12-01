/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

/**
 * Governance / test-case version paths, mirroring the official
 * utils/RouterUtils.ts builders (getDomainVersionsPath,
 * getGlossaryVersionsPath, getGlossaryTermsVersionsPath,
 * getClassificationVersionsPath, getTestCaseVersionPath) and the
 * official constants (DOMAIN_VERSION, GLOSSARY_VERSION,
 * GLOSSARY_TERMS_VERSION[_TAB], TAG_VERSION, TEST_CASE_VERSION
 * [_WITH_TAB], all containing :version).
 *
 * Official getClassificationVersionsPath uses TAG_VERSION
 * `/tags/:fqn/versions/:version` and takes the classification FQN.
 * Official glossary / term version routes still take :id.
 * Official TagPage has no versions navigation or version route;
 * leftover `/governance/tags/:id/versions/:version` resolves onto
 * official `/tag/:fqn` and must not invent `/tag/:fqn/versions/:version`.
 *
 * Route names:
 *  glossary-version, glossary-term-version, glossary-term-version-tab
 *  (official /glossary/:id/versions/:version and
 *  /glossary-term/:id/versions/:version[/:tab]); invented
 *  /governance/glossaries|terms/.../versions/... paths redirect to
 *  those official names (legacy names governance-glossary-version,
 *  governance-term-version, governance-term-version-tab).
 *  classification-official-version is official TAG_VERSION
 *  `/tags/:fqn/versions/:version`. Leftover
 *  governance-classification-version resolves onto that official
 *  FQN route. Leftover governance-tag-version resolves onto
 *  official /tag/:fqn. Other leftover kinds stay on
 *  GovernanceVersionView: governance-domain-version,
 *  quality-test-case-version, quality-test-case-version-tab.
 */
import {
  getDataProductDetailsPath,
  getDataProductVersionPath as officialDataProductVersionPath,
  getDomainDetailsPath,
  getDomainVersionPath as officialDomainVersionPath,
} from '@/catalog/marketplacePaths';

export type GovernanceVersionKind = 'domain' | 'dataProduct' | 'glossary' | 'term' | 'classification' | 'tag' | 'testCase';

export function getDomainVersionPath(fqn: string, version: string): string {
  return officialDomainVersionPath(fqn, version);
}

// Official has no getDataProductVersionPath; DataProductsDetailsPage uses
// getVersionPath(EntityType.DATA_PRODUCT, fqn, version[, tab]) which builds
// /dataProduct/:fqn/versions/:version[/:tab]. This is that helper.
export function getDataProductVersionPath(fqn: string, version: string, tab?: string): string {
  return officialDataProductVersionPath(fqn, version, tab);
}

export function getGlossaryVersionPath(id: string, version: string): string {
  // Official GLOSSARY_VERSION: /glossary/:id/versions/:version
  return `/glossary/${encodeURIComponent(id)}/versions/${encodeURIComponent(version)}`;
}

export function getGlossaryTermVersionPath(id: string, version: string, tab?: string): string {
  // Official GLOSSARY_TERMS_VERSION / GLOSSARY_TERMS_VERSION_TAB
  const base = `/glossary-term/${encodeURIComponent(id)}/versions/${encodeURIComponent(version)}`;
  return tab ? `${base}/${encodeURIComponent(tab)}` : base;
}

export function getClassificationVersionPath(fqn: string, version: string): string {
  // Official TAG_VERSION / getClassificationVersionsPath.
  return `/tags/${encodeURIComponent(fqn)}/versions/${encodeURIComponent(version)}`;
}

// Official TagPage has no version route. This leftover builder is kept
// only so older callers can still name the path that now resolves onto
// official `/tag/:fqn`. Do not add `/tag/:fqn/versions/:version`.
export function getTagVersionPath(id: string, version: string): string {
  return `/governance/tags/${encodeURIComponent(id)}/versions/${encodeURIComponent(version)}`;
}

export function getTestCaseVersionPath(id: string, version: string, tab?: string): string {
  const base = `/quality/test-cases/${encodeURIComponent(id)}/versions/${encodeURIComponent(version)}`;
  return tab ? `${base}/${encodeURIComponent(tab)}` : base;
}

export function getGovernanceVersionPath(kind: GovernanceVersionKind, id: string, version: string, tab?: string): string {
  switch (kind) {
    case 'domain':
      return getDomainVersionPath(id, version);
    case 'dataProduct':
      return getDataProductVersionPath(id, version, tab);
    case 'glossary':
      return getGlossaryVersionPath(id, version);
    case 'term':
      return getGlossaryTermVersionPath(id, version, tab);
    case 'classification':
      return getClassificationVersionPath(id, version);
    case 'tag':
      return getTagVersionPath(id, version);
    case 'testCase':
      return getTestCaseVersionPath(id, version, tab);
  }
}

export function getGovernanceDetailPath(kind: GovernanceVersionKind, id: string): string {
  switch (kind) {
    case 'domain':
      return getDomainDetailsPath(id);
    case 'dataProduct':
      return getDataProductDetailsPath(id);
    case 'glossary':
      return `/governance/glossaries/${encodeURIComponent(id)}`;
    case 'term':
      return `/governance/terms/${encodeURIComponent(id)}`;
    case 'classification':
      return `/governance/classifications/${encodeURIComponent(id)}`;
    case 'tag':
      return `/governance/tags/${encodeURIComponent(id)}`;
    case 'testCase':
      return `/quality/test-cases/${encodeURIComponent(id)}`;
  }
}
