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

import { Provenance, Status } from '../generated/api/data/updateTermRelation';
import APIClient from './axiosClient';
import {
  getGlossaryPropertyImpact,
  getGlossaryTermAssets,
  getOntologyDataGraph,
  getOntologySummary,
  removeTermRelationById,
  updateTermRelationById,
} from './glossaryAPI';

jest.mock('./axiosClient', () => ({
  delete: jest.fn(),
  get: jest.fn(),
  patch: jest.fn(),
  post: jest.fn(),
  put: jest.fn(),
}));

const mockedApiClient = APIClient as jest.Mocked<typeof APIClient>;

describe('glossaryAPI stable relationship operations', () => {
  beforeEach(() => {
    jest.clearAllMocks();
  });

  it('updates exactly one relationship by its stable ID', async () => {
    const update = {
      provenance: Provenance.Imported,
      relationType: 'partOf',
      status: Status.Approved,
    };
    const response = { data: { id: 'term-id' } };
    mockedApiClient.put.mockResolvedValue(response);

    const result = await updateTermRelationById(
      'term-id',
      'relationship-id',
      update
    );

    expect(mockedApiClient.put).toHaveBeenCalledWith(
      '/glossaryTerms/term-id/relations/id/relationship-id',
      update
    );
    expect(result).toEqual(response.data);
  });

  it('deletes exactly one relationship by its stable ID', async () => {
    const response = { data: { id: 'term-id' } };
    mockedApiClient.delete.mockResolvedValue(response);

    const result = await removeTermRelationById('term-id', 'relationship-id');

    expect(mockedApiClient.delete).toHaveBeenCalledWith(
      '/glossaryTerms/term-id/relations/id/relationship-id'
    );
    expect(result).toEqual(response.data);
  });

  it('uses typed bounded ontology routes and glossary asset references', async () => {
    const controller = new AbortController();
    mockedApiClient.get
      .mockResolvedValueOnce({ data: { totalTerms: 3 } })
      .mockResolvedValueOnce({ data: { clusters: [] } })
      .mockResolvedValueOnce({ data: { data: [], paging: { total: 0 } } });

    await getOntologySummary(
      { limit: 5, offset: 0, parent: 'Commerce' },
      controller.signal
    );
    await getOntologyDataGraph({
      assetPreviewSize: 4,
      connectedTermLimit: 48,
      edgeLimit: 100,
      limit: 12,
      lineageEdgeLimit: 100,
      offset: 0,
      parent: 'Commerce',
    });
    await getGlossaryTermAssets('term-id', 6, 4, controller.signal);

    expect(mockedApiClient.get).toHaveBeenNthCalledWith(
      1,
      '/glossaryTerms/ontology/summary',
      {
        params: { limit: 5, offset: 0, parent: 'Commerce' },
        signal: controller.signal,
      }
    );
    expect(mockedApiClient.get).toHaveBeenNthCalledWith(
      2,
      '/glossaryTerms/ontology/data',
      {
        params: {
          assetPreviewSize: 4,
          connectedTermLimit: 48,
          edgeLimit: 100,
          limit: 12,
          lineageEdgeLimit: 100,
          offset: 0,
          parent: 'Commerce',
        },
        signal: undefined,
      }
    );
    expect(mockedApiClient.get).toHaveBeenNthCalledWith(
      3,
      '/glossaryTerms/term-id/assets',
      {
        params: { limit: 6, offset: 4 },
        signal: controller.signal,
      }
    );
  });
});

describe('glossaryAPI property impact', () => {
  const impact = {
    termsWithValues: 2,
    termsWithValuesSample: [],
    termsMissingValue: 3,
    termsMissingValueSample: [],
  };

  it('reads the impact on a term, escaping the property name in the path', async () => {
    mockedApiClient.get.mockResolvedValue({ data: impact });

    const result = await getGlossaryPropertyImpact(
      'glossaryTerm',
      'term-id',
      'Sla tier #1?'
    );

    expect(mockedApiClient.get).toHaveBeenCalledWith(
      '/glossaryTerms/term-id/propertyDefinitions/Sla%20tier%20%231%3F/impact'
    );
    expect(result).toEqual(impact);
  });

  it('reads the impact on a glossary from the glossary path', async () => {
    mockedApiClient.get.mockResolvedValue({ data: impact });

    await getGlossaryPropertyImpact('glossary', 'glossary-id', 'Owner');

    expect(mockedApiClient.get).toHaveBeenCalledWith(
      '/glossaries/glossary-id/propertyDefinitions/Owner/impact'
    );
  });
});
