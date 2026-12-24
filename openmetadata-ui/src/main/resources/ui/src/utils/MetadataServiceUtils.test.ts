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
import purviewConnection from '../../public/jsons/connectionSchemas/connections/metadata/purviewConnection.json';
import { COMMON_UI_SCHEMA } from '../constants/ServiceUISchema.constant';
import { MetadataServiceType } from '../generated/entity/services/metadataService';
import { getMetadataConfig } from './MetadataServiceUtils';
import serviceUtilClassBase from './ServiceUtilClassBase';

// jest.mock() is hoisted above imports; require() inside the factory to avoid
// referencing top-level import bindings before they're initialized.
jest.mock('./loadConnectionSchema', () => {
  const schemas: Record<string, unknown> = {
    'connections/metadata/purviewConnection.json': require('../../public/jsons/connectionSchemas/connections/metadata/purviewConnection.json'),
  };

  return {
    loadConnectionSchema: jest.fn((relativePath: string) =>
      Promise.resolve(schemas[relativePath] ?? {})
    ),
  };
});

describe('MetadataServiceUtils', () => {
  it('loads the Purview connection schema', async () => {
    const config = await getMetadataConfig(MetadataServiceType.Purview);

    expect(config).toEqual({
      schema: { ...purviewConnection },
      uiSchema: { ...COMMON_UI_SCHEMA },
    });
  });

  it('offers Purview when adding a metadata service', () => {
    const { metadataServices } =
      serviceUtilClassBase.getSupportedServiceFromList();

    expect(metadataServices).toContain(MetadataServiceType.Purview);
  });
});
