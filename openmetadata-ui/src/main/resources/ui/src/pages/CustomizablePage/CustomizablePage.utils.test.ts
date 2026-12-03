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

import { EntityType } from '../../enums/entity.enum';
import { getDocumentByFQN } from '../../rest/DocStoreAPI';
import { getPersonaByName } from '../../rest/PersonaAPI';
import { fetchPersonaCustomization } from './CustomizablePage.utils';

jest.mock('../../rest/DocStoreAPI', () => ({
  getDocumentByFQN: jest.fn(),
}));

jest.mock('../../rest/PersonaAPI', () => ({
  getPersonaByName: jest.fn(),
}));

const persona = { id: 'persona-id', name: 'analyst' };
const document = {
  id: 'doc-id',
  name: 'analyst-doc',
  fullyQualifiedName: 'persona.analyst',
  entityType: 'page',
  data: { pages: [] },
};

describe('fetchPersonaCustomization', () => {
  beforeEach(() => {
    jest.resetAllMocks();
    (getPersonaByName as jest.Mock).mockResolvedValue(persona);
  });

  it('returns the persona and its document', async () => {
    (getDocumentByFQN as jest.Mock).mockResolvedValue(document);

    await expect(fetchPersonaCustomization('analyst')).resolves.toEqual({
      persona,
      document,
    });
    expect(getDocumentByFQN).toHaveBeenCalledWith('persona.analyst');
  });

  it('seeds an empty document for this persona when none exists', async () => {
    (getDocumentByFQN as jest.Mock).mockRejectedValue({
      response: { status: 404 },
    });

    await expect(fetchPersonaCustomization('analyst')).resolves.toEqual({
      persona,
      document: {
        name: 'analyst-analyst',
        fullyQualifiedName: 'persona.analyst',
        entityType: EntityType.PAGE,
        data: { pages: [], navigation: null },
      },
    });
  });

  it('returns the error and no document when the document fetch fails', async () => {
    const error = { response: { status: 500 } };
    (getDocumentByFQN as jest.Mock).mockRejectedValue(error);

    const result = await fetchPersonaCustomization('analyst');

    expect(result).toEqual({ persona, error });
    expect(result.document).toBeUndefined();
  });

  it('returns only the error when the persona fetch fails', async () => {
    const error = { response: { status: 500 } };
    (getPersonaByName as jest.Mock).mockRejectedValue(error);
    (getDocumentByFQN as jest.Mock).mockResolvedValue(document);

    await expect(fetchPersonaCustomization('analyst')).resolves.toEqual({
      error,
    });
  });
});
