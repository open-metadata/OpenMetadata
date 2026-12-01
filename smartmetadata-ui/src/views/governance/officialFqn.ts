/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { ApiError } from '@/api/client';
import { getClassification, getClassificationByName } from '@/api/classifications';
import { getDataProduct, getDataProductByName } from '@/api/dataProducts';
import { getDomain, getDomainByName } from '@/api/domains';
import { getGlossary, getGlossaryByFqn } from '@/api/glossaries';
import { getGlossaryTerm, getGlossaryTermByFqn } from '@/api/glossaryTerms';
import { getTag, getTagByFqn } from '@/api/tags';
import { getDecodedFqn } from '@/utils/fqnPaths';

export type OfficialFqnKind = 'glossary-or-term' | 'classification' | 'tag';

export interface ResolvedOfficialFqn {
  kind: 'glossary' | 'term' | 'classification' | 'tag';
  id: string;
  fqn: string;
}

function isNotFound(error: unknown): boolean {
  return error instanceof ApiError && error.status === 404;
}

function decodeParam(raw: string): string {
  try {
    return getDecodedFqn(raw);
  } catch {
    return raw;
  }
}

async function firstFound<T>(attempts: Array<() => Promise<T>>): Promise<T> {
  let lastError: unknown;
  for (const attempt of attempts) {
    try {
      return await attempt();
    } catch (error) {
      lastError = error;
      if (!isNotFound(error)) {
        throw error;
      }
    }
  }
  throw lastError instanceof Error ? lastError : new Error('Entity was not found');
}

/**
 * Resolve an official path FQN (or a leftover id) to the product detail
 * view's id. Official glossary and term pages share `/glossary/:fqn`;
 * classification uses `/tags/:fqn`; tag entity pages use `/tag/:fqn`.
 */
export async function resolveOfficialFqn(
  kind: OfficialFqnKind,
  rawFqn: string,
): Promise<ResolvedOfficialFqn> {
  const fqn = decodeParam(rawFqn);
  if (!fqn) {
    throw new Error('Missing entity name');
  }

  if (kind === 'classification') {
    const entity = await firstFound([
      () => getClassificationByName(fqn),
      () => getClassification(fqn),
    ]);
    if (!entity.id) {
      throw new Error('Classification response was missing id');
    }
    return { kind: 'classification', id: entity.id, fqn: entity.fullyQualifiedName || fqn };
  }

  if (kind === 'tag') {
    const entity = await firstFound([() => getTagByFqn(fqn), () => getTag(fqn)]);
    if (!entity.id) {
      throw new Error('Tag response was missing id');
    }
    return { kind: 'tag', id: entity.id, fqn: entity.fullyQualifiedName || fqn };
  }

  const looksLikeTerm = fqn.includes('.');
  const termFirst = looksLikeTerm
    ? [() => getGlossaryTermByFqn(fqn), () => getGlossaryTerm(fqn)]
    : [() => getGlossaryTermByFqn(fqn)];
  const glossaryAttempts = [() => getGlossaryByFqn(fqn), () => getGlossary(fqn)];

  if (looksLikeTerm) {
    try {
      const term = await firstFound(termFirst);
      if (!term.id) {
        throw new Error('Glossary term response was missing id');
      }
      return { kind: 'term', id: term.id, fqn: term.fullyQualifiedName || fqn };
    } catch (error) {
      if (!isNotFound(error)) {
        throw error;
      }
    }
  }

  try {
    const glossary = await firstFound(glossaryAttempts);
    if (!glossary.id) {
      throw new Error('Glossary response was missing id');
    }
    return { kind: 'glossary', id: glossary.id, fqn: glossary.fullyQualifiedName || fqn };
  } catch (error) {
    if (!isNotFound(error) && looksLikeTerm) {
      throw error;
    }
  }

  const term = await firstFound(termFirst);
  if (!term.id) {
    throw new Error('Glossary term response was missing id');
  }
  return { kind: 'term', id: term.id, fqn: term.fullyQualifiedName || fqn };
}
export type LeftoverGovernanceKind = 'glossary' | 'term' | 'classification' | 'tag' | 'domain' | 'dataProduct';

const ENTITY_UUID =
  /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

function isEntityUuid(value: string): boolean {
  return ENTITY_UUID.test(value);
}

function leftoverOfficialLocation(
  kind: LeftoverGovernanceKind,
  fqn: string,
): { name: string; params?: Record<string, string> } {
  if (kind === 'classification') {
    return { name: 'classification-official', params: { fqn } };
  }
  if (kind === 'tag') {
    return { name: 'tag-official', params: { fqn } };
  }
  if (kind === 'domain') {
    return { name: 'governance-domain', params: { fqn } };
  }
  if (kind === 'dataProduct') {
    return { name: 'governance-data-product', params: { fqn } };
  }
  return { name: 'glossary-official', params: { fqn } };
}

function leftoverListLocation(
  kind: LeftoverGovernanceKind,
): { name: string; params?: Record<string, string> } {
  if (kind === 'classification' || kind === 'tag') {
    return { name: 'governance-classifications' };
  }
  if (kind === 'domain') {
    return { name: 'governance-domains' };
  }
  if (kind === 'dataProduct') {
    return { name: 'governance-data-products' };
  }
  return { name: 'governance-glossaries' };
}

async function resolveLeftoverFqn(kind: LeftoverGovernanceKind, id: string): Promise<string> {
  if (kind === 'classification') {
    const attempts = isEntityUuid(id)
      ? [() => getClassification(id), () => getClassificationByName(id)]
      : [() => getClassificationByName(id), () => getClassification(id)];
    const entity = await firstFound(attempts);
    return entity.fullyQualifiedName || entity.name || id;
  }
  if (kind === 'tag') {
    const attempts = isEntityUuid(id)
      ? [() => getTag(id), () => getTagByFqn(id)]
      : [() => getTagByFqn(id), () => getTag(id)];
    const entity = await firstFound(attempts);
    return entity.fullyQualifiedName || entity.name || id;
  }
  if (kind === 'term') {
    const attempts = isEntityUuid(id)
      ? [() => getGlossaryTerm(id), () => getGlossaryTermByFqn(id)]
      : [() => getGlossaryTermByFqn(id), () => getGlossaryTerm(id)];
    const entity = await firstFound(attempts);
    return entity.fullyQualifiedName || entity.name || id;
  }
  if (kind === 'domain') {
    const attempts = isEntityUuid(id)
      ? [() => getDomain(id), () => getDomainByName(id)]
      : [() => getDomainByName(id), () => getDomain(id)];
    const entity = await firstFound(attempts);
    return entity.fullyQualifiedName || entity.name || id;
  }
  if (kind === 'dataProduct') {
    const attempts = isEntityUuid(id)
      ? [() => getDataProduct(id), () => getDataProductByName(id)]
      : [() => getDataProductByName(id), () => getDataProduct(id)];
    const entity = await firstFound(attempts);
    return entity.fullyQualifiedName || entity.name || id;
  }
  const attempts = isEntityUuid(id)
    ? [() => getGlossary(id), () => getGlossaryByFqn(id)]
    : [() => getGlossaryByFqn(id), () => getGlossary(id)];
  const entity = await firstFound(attempts);
  return entity.fullyQualifiedName || entity.name || id;
}

/**
 * Resolve a leftover `/governance/{glossaries|classifications|terms|tags}/:id`
 * param (UUID or already an FQN) onto the official go-forward route.
 * Official has no residual live id shape for these pages; old links must
 * still reach `/glossary/:fqn`, `/tags/:fqn`, or `/tag/:fqn`. A lookup
 * failure keeps the official path with the raw param so the official
 * page, not a second IA, shows the error.
 */
export async function resolveLeftoverGovernanceLocation(
  kind: LeftoverGovernanceKind,
  rawId: string,
): Promise<{ name: string; params?: Record<string, string> }> {
  const id = decodeParam(rawId).trim();
  if (!id) {
    return leftoverListLocation(kind);
  }
  try {
    const fqn = await resolveLeftoverFqn(kind, id);
    return leftoverOfficialLocation(kind, fqn);
  } catch {
    return leftoverOfficialLocation(kind, id);
  }
}

/**
 * Resolve leftover classification / tag version paths. Official
 * classification versions are TAG_VERSION `/tags/:fqn/versions/:version`.
 * Official TagPage has no versions page; leftover tag version paths
 * resolve onto official `/tag/:fqn` so a second IA is not kept.
 * Lookup failure keeps the official path with the raw param.
 */
export async function resolveLeftoverGovernanceVersionLocation(
  kind: LeftoverGovernanceKind,
  rawId: string,
  version: string,
): Promise<{ name: string; params?: Record<string, string> }> {
  if (kind === 'tag') {
    return resolveLeftoverGovernanceLocation('tag', rawId);
  }
  if (kind === 'domain' || kind === 'dataProduct') {
    const id = decodeParam(rawId).trim();
    const decodedVersion = decodeParam(version).trim() || version;
    const listName = kind === 'domain' ? 'governance-domains' : 'governance-data-products';
    const versionName = kind === 'domain' ? 'governance-domain-version' : 'data-product-official-version';
    if (!id) {
      return { name: listName };
    }
    try {
      const fqn = await resolveLeftoverFqn(kind, id);
      return { name: versionName, params: { fqn, version: decodedVersion } };
    } catch {
      return { name: versionName, params: { fqn: id, version: decodedVersion } };
    }
  }
  if (kind !== 'classification') {
    return resolveLeftoverGovernanceLocation(kind, rawId);
  }
  const id = decodeParam(rawId).trim();
  const decodedVersion = decodeParam(version).trim() || version;
  if (!id) {
    return leftoverListLocation('classification');
  }
  try {
    const fqn = await resolveLeftoverFqn('classification', id);
    return { name: 'classification-official-version', params: { fqn, version: decodedVersion } };
  } catch {
    return { name: 'classification-official-version', params: { fqn: id, version: decodedVersion } };
  }
}

declare module 'vue-router' {
  interface RouteMeta {
    officialFqnKind?: OfficialFqnKind;
    leftoverOfficialRedirect?: LeftoverGovernanceKind;
  }
}
