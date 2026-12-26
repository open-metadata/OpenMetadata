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
import { Document } from '../../../../../../generated/entity/docStore/document';
import { Persona } from '../../../../../../generated/entity/teams/persona';
import {
  createDocument,
  getDocumentByFQN,
  updateDocument,
} from '../../../../../../rest/DocStoreAPI';
import { deleteEntity } from '../../../../../../rest/miscAPI';
import { createPersona } from '../../../../../../rest/PersonaAPI';
import { patchTeamDetail } from '../../../../../../rest/teamsAPI';
import {
  duplicatePersona,
  resetToShippedLayout,
  saveTeamAssignments,
} from './prebuiltPersona.api';

jest.mock('../../../../../../rest/DocStoreAPI', () => ({
  createDocument: jest.fn(),
  getDocumentByFQN: jest.fn(),
  updateDocument: jest.fn(),
}));

jest.mock('../../../../../../rest/miscAPI', () => ({
  deleteEntity: jest.fn(),
}));

jest.mock('../../../../../../rest/PersonaAPI', () => ({
  createPersona: jest.fn(),
}));

jest.mock('../../../../../../rest/teamsAPI', () => ({
  patchTeamDetail: jest.fn(),
}));

const PERSONA = {
  id: 'p1',
  name: 'MarketplaceConsumer',
  fullyQualifiedName: 'MarketplaceConsumer',
  description: 'Finds data products.',
  teams: [
    { id: 't1', type: 'team' },
    { id: 't2', type: 'team' },
  ],
} as Persona;

const DOCUMENTS: Record<string, Partial<Document>> = {
  'persona.MarketplaceConsumer': {
    id: 'd1',
    data: { pages: [{ pageType: 'LandingPage', layout: ['edited'] }] },
  },
  'personaDefault.MarketplaceConsumer': {
    id: 'd2',
    data: { pages: [{ pageType: 'LandingPage', layout: ['shipped'] }] },
  },
};

describe('prebuiltPersona.api', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    (getDocumentByFQN as jest.Mock).mockImplementation(async (fqn: string) =>
      structuredClone(DOCUMENTS[fqn])
    );
    (updateDocument as jest.Mock).mockResolvedValue({ id: 'd1' });
    (patchTeamDetail as jest.Mock).mockResolvedValue({});
  });

  it('resets by patching the persona document, never the shipped copy', async () => {
    await resetToShippedLayout('MarketplaceConsumer');

    expect(updateDocument).toHaveBeenCalledTimes(1);

    const [id, patch] = (updateDocument as jest.Mock).mock.calls[0];

    expect(id).toBe('d1');
    expect(JSON.stringify(patch)).toContain('shipped');
  });

  it('duplicates the persona and its layout under the new name', async () => {
    (createPersona as jest.Mock).mockResolvedValue({
      id: 'p2',
      name: 'copy',
      fullyQualifiedName: 'copy',
    });

    await expect(
      duplicatePersona(PERSONA, 'Marketplace (copy)')
    ).resolves.toEqual(expect.objectContaining({ id: 'p2' }));

    expect(createPersona).toHaveBeenCalledWith({
      name: expect.stringMatching(/^MarketplaceConsumer-copy-/),
      description: 'Finds data products.',
      displayName: 'Marketplace (copy)',
    });
    expect(createDocument).toHaveBeenCalledWith(
      expect.objectContaining({
        fullyQualifiedName: 'persona.copy',
        data: expect.objectContaining({
          pages: [{ pageType: 'LandingPage', layout: ['edited'] }],
        }),
      })
    );
  });

  it('removes the copy again when its layout cannot be saved', async () => {
    const error = new Error('no layout');
    (createPersona as jest.Mock).mockResolvedValue({
      id: 'p2',
      name: 'copy',
      fullyQualifiedName: 'copy',
    });
    (createDocument as jest.Mock).mockRejectedValueOnce(error);
    (deleteEntity as jest.Mock).mockResolvedValue({});

    await expect(duplicatePersona(PERSONA, 'copy')).rejects.toBe(error);

    expect(deleteEntity).toHaveBeenCalledWith('personas', 'p2', false, true);
  });

  it('updates only the teams that were added or removed', async () => {
    await saveTeamAssignments(PERSONA, [
      { id: 't2', type: 'team' },
      { id: 't3', type: 'team' },
    ]);

    expect(patchTeamDetail).toHaveBeenCalledTimes(2);
    expect(patchTeamDetail).toHaveBeenCalledWith('t3', [
      {
        op: 'add',
        path: '/defaultPersona',
        value: { id: 'p1', type: 'persona' },
      },
    ]);
    expect(patchTeamDetail).toHaveBeenCalledWith('t1', [
      { op: 'test', path: '/defaultPersona/id', value: 'p1' },
      { op: 'remove', path: '/defaultPersona' },
    ]);
  });

  it('saves the other teams and then reports a team that failed', async () => {
    const error = new Error('no permission');
    (patchTeamDetail as jest.Mock).mockRejectedValueOnce(error);

    await expect(
      saveTeamAssignments({ ...PERSONA, teams: undefined }, [
        { id: 't3', type: 'team' },
        { id: 't4', type: 'team' },
      ])
    ).rejects.toBe(error);

    expect(patchTeamDetail).toHaveBeenCalledTimes(2);
  });
});
