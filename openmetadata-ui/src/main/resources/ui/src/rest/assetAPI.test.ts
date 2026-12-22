/*
 *  Copyright 2026 Collate.
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

import { Include } from '../generated/type/include';
import {
  extractFileMemories,
  FOLDER_MATCH_AGGREGATION_SIZE,
  getContextFileById,
  getFolderMatchCounts,
  listContextFiles,
  listFolderFiles,
} from './assetAPI';
import APIClient from './axiosClient';

jest.mock('./axiosClient', () => ({
  __esModule: true,
  default: {
    get: jest.fn().mockResolvedValue({ data: {} }),
    post: jest.fn(),
  },
}));

const mockGet = APIClient.get as jest.Mock;
const mockPost = APIClient.post as jest.Mock;

describe('getContextFileById', () => {
  beforeEach(() => jest.clearAllMocks());

  it('forwards include so a soft-deleted file can be fetched', async () => {
    // The archive list is loaded with `include: 'deleted'`, so every row there
    // is already soft-deleted. The endpoint defaults to `non-deleted`, which
    // would 404 on an archived file that is still very much present — the
    // async-delete probe relies on being able to ask for it with Include.All.
    await getContextFileById('file-1', Include.All);

    expect(mockGet).toHaveBeenCalledWith(
      '/contextCenter/drive/files/file-1',
      expect.objectContaining({
        params: expect.objectContaining({ include: Include.All }),
      })
    );
  });

  it('omits include when none is given', async () => {
    await getContextFileById('file-1');

    expect(mockGet.mock.calls[0][1].params.include).toBeUndefined();
  });
});

// The status badge shows Not processed from the server's neverExtracted, which a
// read returns only when asked for it.
describe('neverExtracted on file reads', () => {
  beforeEach(() => jest.clearAllMocks());

  it('is requested when a file is fetched by id', async () => {
    await getContextFileById('file-1');

    expect(mockGet.mock.calls[0][1].params.fields.split(',')).toContain(
      'neverExtracted'
    );
  });

  it('is requested when files are listed', async () => {
    mockGet.mockResolvedValueOnce({ data: { data: [], paging: {} } });

    await listContextFiles();

    expect(mockGet.mock.calls[0][1].params.fields.split(',')).toContain(
      'neverExtracted'
    );
  });
});

// Extract and Retry are offered to a file's owners, which a read returns only when asked for them.
describe('owners on file reads', () => {
  beforeEach(() => jest.clearAllMocks());

  it('are requested when a file is fetched by id', async () => {
    await getContextFileById('file-1');

    expect(mockGet.mock.calls[0][1].params.fields.split(',')).toContain(
      'owners'
    );
  });

  it('are requested when files are listed', async () => {
    mockGet.mockResolvedValueOnce({ data: { data: [], paging: {} } });

    await listContextFiles();

    expect(mockGet.mock.calls[0][1].params.fields.split(',')).toContain(
      'owners'
    );
  });
});

// The document panel shows and edits these, so every file read has to bring them.
describe.each(['tags', 'domains', 'dataProducts'])(
  '%s on file reads',
  (field) => {
    beforeEach(() => jest.clearAllMocks());

    it('are requested when a file is fetched by id', async () => {
      await getContextFileById('file-1');

      expect(mockGet.mock.calls[0][1].params.fields.split(',')).toContain(
        field
      );
    });

    it('are requested when files are listed', async () => {
      mockGet.mockResolvedValueOnce({ data: { data: [], paging: {} } });

      await listContextFiles();

      expect(mockGet.mock.calls[0][1].params.fields.split(',')).toContain(
        field
      );
    });
  }
);

describe('extractFileMemories', () => {
  beforeEach(() => jest.clearAllMocks());

  it('asks the server to extract the file and returns the file it now reads', async () => {
    const queued = {
      id: 'file-1',
      name: 'report.pdf',
      processingStatus: 'ExtractingContext',
    };
    mockPost.mockResolvedValueOnce({ data: queued });

    expect(await extractFileMemories('file-1')).toEqual(queued);
    expect(mockPost).toHaveBeenCalledWith(
      '/contextCenter/drive/files/file-1/extract'
    );
  });
});

describe('folder tree reads under the Documents filters', () => {
  const queryFilter = {
    query: { bool: { must: [{ term: { 'tier.tagFQN': 'tier.tier1' } }] } },
  };

  beforeEach(() => jest.clearAllMocks());

  it('counts matches per folder on the search server', async () => {
    mockPost.mockResolvedValueOnce({
      data: {
        hits: { total: { value: 3 } },
        aggregations: {
          'sterms#folder.id': {
            buckets: [
              { key: 'folder-1', doc_count: 1 },
              { key: 'folder-2', doc_count: 1 },
            ],
          },
        },
      },
    });

    const result = await getFolderMatchCounts({
      queryFilter,
      searchText: 'budget',
    });

    expect(mockPost).toHaveBeenCalledWith(
      '/search/aggregate',
      expect.objectContaining({
        index: 'contextFile',
        fieldName: 'folder.id',
        query: JSON.stringify(queryFilter),
        queryText: 'budget',
      })
    );
    expect(result.total).toBe(3);
    expect(result.counts.get('folder-2')).toBe(1);
    expect(result.isTruncated).toBe(false);
  });

  it('reports counts that stop at the bucket cap as incomplete', async () => {
    mockPost.mockResolvedValueOnce({
      data: {
        hits: { total: { value: 5000 } },
        aggregations: {
          'sterms#folder.id': {
            buckets: Array.from(
              { length: FOLDER_MATCH_AGGREGATION_SIZE },
              (_, index) => ({ key: `folder-${index}`, doc_count: 1 })
            ),
          },
        },
      },
    });

    const result = await getFolderMatchCounts({ queryFilter });

    expect(result.isTruncated).toBe(true);
  });

  it('sends no query for search text alone, which the server cannot aggregate on', async () => {
    mockPost.mockResolvedValueOnce({ data: { hits: { total: { value: 0 } } } });

    await getFolderMatchCounts({ searchText: 'runbook' });

    expect(mockPost.mock.calls[0][1]).not.toHaveProperty('query');
  });

  it('reads a folder over the REST list when unfiltered', async () => {
    mockGet.mockResolvedValueOnce({
      data: { data: [{ id: 'f1' }], paging: { after: 'next' } },
    });

    const result = await listFolderFiles('folder-1', 10);

    expect(mockGet.mock.calls[0][0]).toBe('/contextCenter/drive/files');
    expect(mockGet.mock.calls[0][1].params).toEqual(
      expect.objectContaining({ folderId: 'folder-1', limit: 10 })
    );
    expect(result).toEqual({ data: [{ id: 'f1' }], after: 'next' });
  });

  it('reads a folder through the search server with the filter when filtered', async () => {
    mockGet.mockResolvedValueOnce({
      data: {
        hits: { total: { value: 12 }, hits: [{ _source: { id: 'f2' } }] },
      },
    });

    const result = await listFolderFiles('folder-1', 10, { queryFilter });

    const params = mockGet.mock.calls[0][1].params;

    expect(mockGet.mock.calls[0][0]).toContain('/search/query');
    expect(params.index).toBe('contextFile');
    expect(JSON.parse(params.query_filter).query.bool.must).toEqual([
      { term: { 'tier.tagFQN': 'tier.tier1' } },
      { term: { 'folder.id': 'folder-1' } },
    ]);
    expect(result).toEqual({ data: [{ id: 'f2' }], after: '2' });
  });
});
