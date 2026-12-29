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

const clickzettaSchema = { title: 'ClickzettaConnection' };

jest.mock('./loadConnectionSchema', () => ({
  loadConnectionSchema: jest.fn(() => Promise.resolve(clickzettaSchema)),
}));

import { SERVICE_TYPE_WITH_DISPLAY_NAME } from '../constants/ServiceType.constant';
import { DatabaseServiceType } from '../generated/entity/services/databaseService';
import { getFormattedDataAssetServiceType } from './DataAssetServiceUtils';
import { getDatabaseConfig } from './DatabaseServicePureUtils';
import { FormattedDatabaseServiceType } from './EntityUtils.interface';
import { loadConnectionSchema } from './loadConnectionSchema';
import { getServiceIcon } from './ServiceIconUtils';

describe('DatabaseServicePureUtils', () => {
  it('shows the SAP application service with its own OData form', async () => {
    const type = DatabaseServiceType.SapS4HanaApplication;
    const label = 'SAP S/4HANA Application';

    expect(SERVICE_TYPE_WITH_DISPLAY_NAME.get(type)).toBe(label);
    expect(getFormattedDataAssetServiceType(type)).toBe(label);
    expect(FormattedDatabaseServiceType[type]).toBe(label);
    expect(getServiceIcon(type)).toBeDefined();

    await getDatabaseConfig(type);

    expect(loadConnectionSchema).toHaveBeenCalledWith(
      'connections/database/sapS4HanaApplicationConnection.json'
    );
  });

  it('loads the Clickzetta connection schema', async () => {
    const config = await getDatabaseConfig(DatabaseServiceType.Clickzetta);

    expect(config.schema).toEqual(clickzettaSchema);
    expect(loadConnectionSchema).toHaveBeenCalledWith(
      'connections/database/clickzettaConnection.json'
    );
  });
});
