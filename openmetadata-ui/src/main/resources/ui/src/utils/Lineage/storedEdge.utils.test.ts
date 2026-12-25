/*
 *  Copyright 2025 Collate.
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

import type { AddLineage } from '../../generated/api/lineage/addLineage';
import { getLineageEdgeDetails } from '../../rest/lineageAPI';
import { withUnseenSql } from './storedEdge.utils';

jest.mock('../../rest/lineageAPI', () => ({
  getLineageEdgeDetails: jest.fn(),
}));

const mockStored = getLineageEdgeDetails as jest.Mock;

const edge = (sqlQuery: string): AddLineage => ({
  edge: {
    fromEntity: { id: 'a', type: 'table' },
    toEntity: { id: 'b', type: 'table' },
    lineageDetails: { description: 'nightly', sqlQuery },
  },
});

describe('withUnseenSql', () => {
  beforeEach(() => jest.resetAllMocks());

  it('adds the stored SQL when the page had none', async () => {
    mockStored.mockResolvedValue({ sqlQuery: 'SELECT 1', description: 'old' });

    await expect(withUnseenSql(edge(''))).resolves.toEqual(edge('SELECT 1'));
  });

  it('leaves SQL the page had alone, without asking', async () => {
    const shown = edge('SELECT 2');

    await expect(withUnseenSql(shown)).resolves.toBe(shown);
    expect(mockStored).not.toHaveBeenCalled();
  });

  it('leaves a new edge as it is', async () => {
    mockStored.mockRejectedValue({ response: { status: 404 } });
    const drawn = edge('');

    await expect(withUnseenSql(drawn)).resolves.toBe(drawn);
  });

  it('fails rather than save an edge that may lose its SQL', async () => {
    const error = { response: { status: 500 } };
    mockStored.mockRejectedValue(error);

    await expect(withUnseenSql(edge(''))).rejects.toBe(error);
  });
});
