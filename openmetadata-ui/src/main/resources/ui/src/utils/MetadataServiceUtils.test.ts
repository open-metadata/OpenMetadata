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

import purviewConnectionSchema from '../../public/jsons/connectionSchemas/connections/metadata/purviewConnection.json';
import { MetadataServiceType } from '../generated/entity/services/metadataService';
import { loadConnectionSchema } from './loadConnectionSchema';
import { getMetadataConfig } from './MetadataServiceUtils';

jest.mock('./loadConnectionSchema', () => ({
  loadConnectionSchema: jest.fn(),
}));

const mockLoadConnectionSchema = jest.mocked(loadConnectionSchema);

describe('MetadataServiceUtils', () => {
  beforeEach(() => {
    jest.resetAllMocks();
  });

  it('loads the Purview connection schema', async () => {
    const purviewSchema = { title: 'PurviewConnection' };
    mockLoadConnectionSchema.mockResolvedValue(purviewSchema);

    const result = await getMetadataConfig(MetadataServiceType.Purview);

    expect(result.schema).toEqual(purviewSchema);
    expect(mockLoadConnectionSchema).toHaveBeenCalledWith(
      'connections/metadata/purviewConnection.json'
    );
  });

  it('leaves Python mapping-pattern validation to the source', () => {
    expect(
      purviewConnectionSchema.definitions.assetMapping.properties
        .qualifiedNamePattern
    ).not.toHaveProperty('format');
  });
});
