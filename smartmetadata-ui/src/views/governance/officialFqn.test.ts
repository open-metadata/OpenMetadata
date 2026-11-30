/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '@/api/client';

vi.mock('@/api/classifications', () => ({
  getClassification: vi.fn(),
  getClassificationByName: vi.fn(),
}));
vi.mock('@/api/glossaries', () => ({
  getGlossary: vi.fn(),
  getGlossaryByFqn: vi.fn(),
}));
vi.mock('@/api/glossaryTerms', () => ({
  getGlossaryTerm: vi.fn(),
  getGlossaryTermByFqn: vi.fn(),
}));
vi.mock('@/api/tags', () => ({
  getTag: vi.fn(),
  getTagByFqn: vi.fn(),
}));

import { getClassification, getClassificationByName } from '@/api/classifications';
import { getGlossary, getGlossaryByFqn } from '@/api/glossaries';
import { getGlossaryTerm, getGlossaryTermByFqn } from '@/api/glossaryTerms';
import { getTag, getTagByFqn } from '@/api/tags';
import { resolveLeftoverGovernanceLocation, resolveLeftoverGovernanceVersionLocation, resolveOfficialFqn } from './officialFqn';

const notFound = () => Promise.reject(new ApiError(404, '', 'not found'));

describe('resolveOfficialFqn', () => {
  beforeEach(() => {
    vi.mocked(getClassification).mockReset();
    vi.mocked(getClassificationByName).mockReset();
    vi.mocked(getGlossary).mockReset();
    vi.mocked(getGlossaryByFqn).mockReset();
    vi.mocked(getGlossaryTerm).mockReset();
    vi.mocked(getGlossaryTermByFqn).mockReset();
    vi.mocked(getTag).mockReset();
    vi.mocked(getTagByFqn).mockReset();
  });

  it('resolves a glossary name through GET-by-name and does not guess a term', async () => {
    vi.mocked(getGlossaryByFqn).mockResolvedValue({
      id: 'g1',
      name: 'Business',
      fullyQualifiedName: 'Business',
    });
    await expect(resolveOfficialFqn('glossary-or-term', 'Business')).resolves.toEqual({
      kind: 'glossary',
      id: 'g1',
      fqn: 'Business',
    });
    expect(getGlossaryTermByFqn).not.toHaveBeenCalled();
  });

  it('resolves a dotted FQN as a glossary term first (official /glossary/:fqn)', async () => {
    vi.mocked(getGlossaryTermByFqn).mockResolvedValue({
      id: 't1',
      name: 'Customer',
      fullyQualifiedName: 'Business.Customer',
    });
    await expect(resolveOfficialFqn('glossary-or-term', 'Business.Customer')).resolves.toEqual({
      kind: 'term',
      id: 't1',
      fqn: 'Business.Customer',
    });
    expect(getGlossaryByFqn).not.toHaveBeenCalled();
  });

  it('falls back from a missing term FQN to a glossary name', async () => {
    vi.mocked(getGlossaryTermByFqn).mockImplementation(notFound);
    vi.mocked(getGlossaryTerm).mockImplementation(notFound);
    vi.mocked(getGlossaryByFqn).mockResolvedValue({
      id: 'g2',
      name: 'Business.Glossary',
      fullyQualifiedName: 'Business.Glossary',
    });
    await expect(resolveOfficialFqn('glossary-or-term', 'Business.Glossary')).resolves.toMatchObject({
      kind: 'glossary',
      id: 'g2',
    });
  });

  it('resolves a classification through official /classifications/name/{fqn}', async () => {
    vi.mocked(getClassificationByName).mockResolvedValue({
      id: 'c1',
      name: 'PII',
      fullyQualifiedName: 'PII',
    });
    await expect(resolveOfficialFqn('classification', 'PII')).resolves.toEqual({
      kind: 'classification',
      id: 'c1',
      fqn: 'PII',
    });
  });

  it('resolves a tag entity through official /tags/name/{fqn}', async () => {
    vi.mocked(getTagByFqn).mockResolvedValue({
      id: 'tag-1',
      name: 'Sensitive',
      fullyQualifiedName: 'PII.Sensitive',
    } as never);
    await expect(resolveOfficialFqn('tag', 'PII.Sensitive')).resolves.toEqual({
      kind: 'tag',
      id: 'tag-1',
      fqn: 'PII.Sensitive',
    });
  });

  it('decodes an encoded FQN before calling the name API', async () => {
    vi.mocked(getGlossaryByFqn).mockResolvedValue({
      id: 'g3',
      name: 'Data Quality',
      fullyQualifiedName: 'Data Quality',
    });
    await resolveOfficialFqn('glossary-or-term', 'Data%20Quality');
    expect(getGlossaryByFqn).toHaveBeenCalledWith('Data Quality');
  });
});

describe('resolveLeftoverGovernanceLocation', () => {
  beforeEach(() => {
    vi.mocked(getClassification).mockReset();
    vi.mocked(getClassificationByName).mockReset();
    vi.mocked(getGlossary).mockReset();
    vi.mocked(getGlossaryByFqn).mockReset();
    vi.mocked(getGlossaryTerm).mockReset();
    vi.mocked(getGlossaryTermByFqn).mockReset();
    vi.mocked(getTag).mockReset();
    vi.mocked(getTagByFqn).mockReset();
  });

  const glossaryId = '3d1f9a6e-2b14-4c0a-9e8f-7a6b5c4d3e2f';
  const classificationId = 'aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee';

  it('looks up a glossary UUID and returns the official /glossary/:fqn route', async () => {
    vi.mocked(getGlossary).mockResolvedValue({
      id: glossaryId,
      name: 'Business',
      fullyQualifiedName: 'Business',
    });
    await expect(resolveLeftoverGovernanceLocation('glossary', glossaryId)).resolves.toEqual({
      name: 'glossary-official',
      params: { fqn: 'Business' },
    });
    expect(getGlossary).toHaveBeenCalledWith(glossaryId);
    expect(getGlossaryByFqn).not.toHaveBeenCalled();
  });

  it('treats a leftover glossary name as an FQN and does not look it up by id first', async () => {
    vi.mocked(getGlossaryByFqn).mockResolvedValue({
      id: 'g1',
      name: 'Business',
      fullyQualifiedName: 'Business',
    });
    await expect(resolveLeftoverGovernanceLocation('glossary', 'Business')).resolves.toEqual({
      name: 'glossary-official',
      params: { fqn: 'Business' },
    });
    expect(getGlossaryByFqn).toHaveBeenCalledWith('Business');
    expect(getGlossary).not.toHaveBeenCalled();
  });

  it('looks up a classification UUID and returns official /tags/:fqn', async () => {
    vi.mocked(getClassification).mockResolvedValue({
      id: classificationId,
      name: 'PII',
      fullyQualifiedName: 'PII',
    });
    await expect(
      resolveLeftoverGovernanceLocation('classification', classificationId),
    ).resolves.toEqual({
      name: 'classification-official',
      params: { fqn: 'PII' },
    });
    expect(getClassification).toHaveBeenCalledWith(classificationId);
    expect(getClassificationByName).not.toHaveBeenCalled();
  });

  it('resolves leftover term and tag ids onto official /glossary/:fqn and /tag/:fqn', async () => {
    vi.mocked(getGlossaryTerm).mockResolvedValue({
      id: glossaryId,
      name: 'Customer',
      fullyQualifiedName: 'Business.Customer',
    });
    vi.mocked(getTag).mockResolvedValue({
      id: classificationId,
      name: 'Sensitive',
      fullyQualifiedName: 'PII.Sensitive',
    } as never);
    await expect(resolveLeftoverGovernanceLocation('term', glossaryId)).resolves.toEqual({
      name: 'glossary-official',
      params: { fqn: 'Business.Customer' },
    });
    await expect(resolveLeftoverGovernanceLocation('tag', classificationId)).resolves.toEqual({
      name: 'tag-official',
      params: { fqn: 'PII.Sensitive' },
    });
  });

  it('falls through to the official FQN path when the leftover id cannot be loaded', async () => {
    vi.mocked(getGlossary).mockImplementation(notFound);
    vi.mocked(getGlossaryByFqn).mockImplementation(notFound);
    await expect(resolveLeftoverGovernanceLocation('glossary', glossaryId)).resolves.toEqual({
      name: 'glossary-official',
      params: { fqn: glossaryId },
    });
  });

  it('sends an empty leftover id to the official list, not a second IA', async () => {
    await expect(resolveLeftoverGovernanceLocation('glossary', '  ')).resolves.toEqual({
      name: 'governance-glossaries',
    });
    await expect(resolveLeftoverGovernanceLocation('classification', '')).resolves.toEqual({
      name: 'governance-classifications',
    });
  });

  it('resolves leftover classification version ids onto official /tags/:fqn/versions/:version', async () => {
    vi.mocked(getClassification).mockResolvedValue({
      id: classificationId,
      name: 'PII',
      fullyQualifiedName: 'PII',
    });
    await expect(
      resolveLeftoverGovernanceVersionLocation('classification', classificationId, '0.2'),
    ).resolves.toEqual({
      name: 'classification-official-version',
      params: { fqn: 'PII', version: '0.2' },
    });
  });

  it('resolves leftover tag version paths onto official /tag/:fqn, not a tag version page', async () => {
    vi.mocked(getTag).mockResolvedValue({
      id: classificationId,
      name: 'Sensitive',
      fullyQualifiedName: 'PII.Sensitive',
    } as never);
    await expect(
      resolveLeftoverGovernanceVersionLocation('tag', classificationId, '0.2'),
    ).resolves.toEqual({
      name: 'tag-official',
      params: { fqn: 'PII.Sensitive' },
    });
  });
});
