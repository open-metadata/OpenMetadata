import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

vi.mock('./csvJobs', () => ({
  notifyCsvJobsRefresh: vi.fn(),
}));

import { exportClassificationInCSVFormat, getClassificationByName } from './classifications';
import { notifyCsvJobsRefresh } from './csvJobs';
import { importGlossaryOntology } from './glossaries';
import { getGlossaryTerm, moveGlossaryTerm } from './glossaryTerms';
import { getTag } from './tags';

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

describe('governance manage-menu official APIs', () => {
  beforeEach(() => {
    vi.stubGlobal('fetch', vi.fn());
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it('maps classification provider from the official payload', async () => {
    vi.mocked(fetch).mockResolvedValueOnce(
      jsonResponse({ id: 'c1', name: 'Tier', provider: 'system', owners: [] }),
    );
    const classification = await getClassificationByName('Tier');
    expect(classification.provider).toBe('system');
  });

  it('exports a classification via official exportAsync and refreshes the CSV tray', async () => {
    vi.mocked(fetch).mockResolvedValueOnce(jsonResponse({ jobId: 'job-c' }));
    const job = await exportClassificationInCSVFormat('PII');
    expect(job).toEqual({ jobId: 'job-c' });
    expect(notifyCsvJobsRefresh).toHaveBeenCalled();
    const url = String(vi.mocked(fetch).mock.calls[0]?.[0]);
    expect(url).toContain('/api/v1/classifications/name/PII/exportAsync');
  });

  it('moves a glossary term via official moveAsync', async () => {
    vi.mocked(fetch).mockResolvedValueOnce(
      jsonResponse({
        jobId: 'move-1',
        message: 'queued',
        status: 'COMPLETED',
        fullyQualifiedName: 'Finance.revenue',
      }),
    );
    const result = await moveGlossaryTerm('term-1', {
      id: 'g2',
      type: 'glossary',
      fullyQualifiedName: 'Finance',
    });
    expect(result.jobId).toBe('move-1');
    expect(result.fullyQualifiedName).toBe('Finance.revenue');
    const [url, init] = vi.mocked(fetch).mock.calls[0] ?? [];
    expect(String(url)).toContain('/api/v1/glossaryTerms/term-1/moveAsync');
    expect(init?.method).toBe('PUT');
  });

  it('imports glossary ontology as official text/plain importRdf', async () => {
    vi.mocked(fetch).mockResolvedValueOnce(
      jsonResponse({
        dryRun: true,
        glossariesCreated: 0,
        termsCreated: 2,
        termsUpdated: 1,
        relationsAdded: 0,
        conceptMappingsAdded: 0,
        customPropertiesCreated: 0,
        relationTypesRegistered: 0,
        messages: [],
      }),
    );
    const result = await importGlossaryOntology({
      name: 'Business',
      data: '@prefix skos: <http://www.w3.org/2004/02/skos/core#> .',
      dryRun: true,
      format: 'turtle',
    });
    expect(result.termsCreated).toBe(2);
    const [url, init] = vi.mocked(fetch).mock.calls[0] ?? [];
    expect(String(url)).toContain('/api/v1/glossaries/name/Business/importRdf');
    expect(String(url)).toContain('dryRun=true');
    expect(String(url)).toContain('format=turtle');
    expect(init?.method).toBe('PUT');
  });

  it('maps style onto glossary terms and tags', async () => {
    vi.mocked(fetch)
      .mockResolvedValueOnce(
        jsonResponse({
          id: 'term-1',
          name: 'revenue',
          style: { color: '#005587', iconURL: 'https://example.com/i.svg' },
        }),
      )
      .mockResolvedValueOnce(
        jsonResponse({
          id: 't1',
          name: 'pii',
          provider: 'user',
          style: { color: '#111111' },
          owners: [],
        }),
      );
    const term = await getGlossaryTerm('term-1');
    expect(term.style).toEqual({ color: '#005587', iconURL: 'https://example.com/i.svg' });
    const tag = await getTag('t1');
    expect(tag.style).toEqual({ color: '#111111' });
    expect(tag.provider).toBe('user');
  });
});
