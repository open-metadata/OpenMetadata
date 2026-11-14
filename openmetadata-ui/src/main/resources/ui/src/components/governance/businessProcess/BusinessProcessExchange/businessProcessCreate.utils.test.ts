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
import { TeamType } from '../../../../generated/entity/teams/team';
import {
  createBusinessProcess,
  deleteBusinessProcess,
  getBusinessProcessByFqn,
  getBusinessProcessDocument,
  getBusinessProcessDraft,
  getBusinessProcessLinks,
  patchBusinessProcessLinks,
  putBusinessProcessDraft,
} from '../../../../rest/businessProcessAPI';
import { getTeamByName } from '../../../../rest/teamsAPI';
import { getUserByName } from '../../../../rest/userAPI';
import { getEntityByFqnUtil } from '../../../../utils/EntityByFqnUtils';
import { parseBpmnXml } from '../ProcessCanvas/bpmnParse.utils';
import {
  copyDisplayName,
  createBusinessProcessDraft,
  duplicateBusinessProcess,
  hasImportIssues,
  importAsNewDraft,
  isProcessName,
  newBusinessProcessXml,
  randomProcessName,
  withProcessIdentity,
} from './businessProcessCreate.utils';

jest.mock('../../../../rest/businessProcessAPI');
jest.mock('../../../../rest/domainAPI');
jest.mock('../../../../rest/teamsAPI');
jest.mock('../../../../rest/userAPI');
jest.mock('../../../../utils/EntityByFqnUtils', () => ({
  getEntityByFqnUtil: jest.fn(),
}));

const OWNER = { id: 'u1', type: 'user' };
const SOURCE_XML = newBusinessProcessXml('Start');

const created = (name: string) => ({
  id: `id-${name}`,
  name,
  fullyQualifiedName: name,
});

beforeEach(() => {
  jest.resetAllMocks();
  (createBusinessProcess as jest.Mock).mockImplementation(async ({ name }) =>
    created(name)
  );
  (putBusinessProcessDraft as jest.Mock).mockResolvedValue({});
  (deleteBusinessProcess as jest.Mock).mockResolvedValue(undefined);
  (patchBusinessProcessLinks as jest.Mock).mockResolvedValue({});
});

describe('names', () => {
  it('generates Process_ followed by eight base36 characters', () => {
    expect(randomProcessName()).toMatch(/^Process_[0-9a-z]{8}$/);
    expect(isProcessName(randomProcessName())).toBe(true);
  });

  it('refuses names the entity would reject', () => {
    expect(isProcessName('Process_1')).toBe(true);
    expect(isProcessName('1abc')).toBe(false);
    expect(isProcessName('has space')).toBe(false);
    expect(isProcessName(undefined)).toBe(false);
  });

  it('names a duplicate "<name> (copy)"', () => {
    expect(copyDisplayName('Order to Cash')).toBe('Order to Cash (copy)');
  });
});

describe('newBusinessProcessXml', () => {
  it('holds one start event with a diagram shape', () => {
    const parsed = parseBpmnXml(SOURCE_XML);

    expect(
      parsed.ok &&
        [...parsed.model.shapes.values()].map((s) => [s.kind, s.name])
    ).toEqual([['startEvent', 'Start']]);
    expect(parsed.ok && parsed.model.generatedLayout).toBe(false);
  });
});

describe('withProcessIdentity', () => {
  it('renames the process and repoints the references to it', () => {
    const xml = withProcessIdentity(SOURCE_XML, {
      id: 'Process_new',
      name: 'My copy',
    });

    expect(xml).toMatch(
      /<bpmn:process [^>]*id="Process_new"[^>]*name="My copy"/
    );
    expect(xml).toContain('bpmnElement="Process_new"');
    expect(xml).not.toMatch(/Process_(?!new)\w+/);
  });
});

describe('createBusinessProcessDraft', () => {
  it('creates the entity and saves the draft under its generated name', async () => {
    const result = await createBusinessProcessDraft({
      displayName: 'Untitled business process',
      owners: [OWNER],
      xml: SOURCE_XML,
    });

    expect(createBusinessProcess).toHaveBeenCalledWith(
      expect.objectContaining({
        displayName: 'Untitled business process',
        processCategory: 'Core',
        owners: [OWNER],
      })
    );
    expect(putBusinessProcessDraft).toHaveBeenCalledWith(
      result.id,
      expect.stringContaining(`id="${result.name}"`)
    );
  });

  it('retries a taken name with a new suffix', async () => {
    (createBusinessProcess as jest.Mock)
      .mockRejectedValueOnce({ response: { status: 409 } })
      .mockImplementation(async ({ name }) => created(name));

    const result = await createBusinessProcessDraft({
      displayName: 'A',
      owners: [OWNER],
      name: 'Taken',
      xml: SOURCE_XML,
    });

    expect(result.name).toMatch(/^Taken_[0-9a-z]{4}$/);
  });

  it('deletes the new entity when its draft cannot be saved', async () => {
    (putBusinessProcessDraft as jest.Mock).mockRejectedValue(new Error('nope'));

    await expect(
      createBusinessProcessDraft({
        displayName: 'A',
        owners: [OWNER],
        xml: SOURCE_XML,
      })
    ).rejects.toThrow('nope');
    expect(deleteBusinessProcess).toHaveBeenCalledWith(
      expect.stringMatching(/^id-Process_/),
      true
    );
  });
});

describe('duplicateBusinessProcess', () => {
  const source = {
    id: 'src',
    name: 'Process_src',
    fullyQualifiedName: 'Process_src',
    displayName: 'Order to Cash',
  };
  const link = (elementId: string, id: string, extra = {}) => ({
    elementId,
    entity: { id, type: 'table', fullyQualifiedName: `db.${id}` },
    ...extra,
  });

  beforeEach(() => {
    (getBusinessProcessByFqn as jest.Mock).mockResolvedValue({
      description: 'Takes the order',
      processCategory: 'Core',
      domains: [{ fullyQualifiedName: 'Sales' }],
      owners: [{ id: 'finance', type: 'team' }],
      tags: [],
    });
    (getBusinessProcessDraft as jest.Mock).mockResolvedValue({
      xml: SOURCE_XML,
    });
  });

  it('copies the draft as a new "(copy)" draft and the visible links', async () => {
    (getBusinessProcessLinks as jest.Mock).mockResolvedValue({
      links: [
        link('StartEvent_1', 't1'),
        link('StartEvent_1', 't2', { dangling: true }),
      ],
      hiddenLinks: 2,
    });

    const outcome = await duplicateBusinessProcess(source, {
      owner: OWNER,
      startEventName: 'Start',
    });

    expect(createBusinessProcess).toHaveBeenCalledWith(
      expect.objectContaining({
        name: 'Process_srcCopy',
        displayName: 'Order to Cash (copy)',
        owners: [OWNER, { id: 'finance', type: 'team' }],
        domains: ['Sales'],
        description: 'Takes the order',
      })
    );
    expect(getBusinessProcessLinks).toHaveBeenCalledWith('src', 'draft');
    expect(patchBusinessProcessLinks).toHaveBeenCalledWith(
      outcome.businessProcess.id,
      {
        add: [
          { elementId: 'StartEvent_1', entity: { id: 't1', type: 'table' } },
        ],
      }
    );
    expect(outcome).toMatchObject({ failed: [], restricted: 2 });
  });

  it('copies only the explicit owners, not the ones inherited from the domain', async () => {
    (getBusinessProcessByFqn as jest.Mock).mockResolvedValue({
      owners: [
        { id: 'finance', type: 'team' },
        { id: 'domain-owner', type: 'user', inherited: true },
      ],
    });
    (getBusinessProcessLinks as jest.Mock).mockResolvedValue({
      links: [],
      hiddenLinks: 0,
    });

    await duplicateBusinessProcess(source, {
      owner: OWNER,
      startEventName: 'Start',
    });

    expect(createBusinessProcess).toHaveBeenCalledWith(
      expect.objectContaining({
        owners: [OWNER, { id: 'finance', type: 'team' }],
      })
    );
  });

  it('falls back to the published document when the draft is forbidden', async () => {
    (getBusinessProcessDraft as jest.Mock).mockRejectedValue({
      response: { status: 403 },
    });
    (getBusinessProcessDocument as jest.Mock).mockResolvedValue(SOURCE_XML);
    (getBusinessProcessLinks as jest.Mock).mockResolvedValue({
      links: [],
      hiddenLinks: 0,
    });

    await duplicateBusinessProcess(source, {
      owner: OWNER,
      startEventName: 'Start',
    });

    expect(getBusinessProcessDocument).toHaveBeenCalledWith('src');
    expect(getBusinessProcessLinks).toHaveBeenCalledWith('src', 'published');
  });

  it('copies more than 1000 links in requests of at most 1000 and reports only the link the server refuses', async () => {
    (getBusinessProcessLinks as jest.Mock).mockResolvedValue({
      links: Array.from({ length: 2500 }, (_, i) => link(`Task_${i}`, `t${i}`)),
      hiddenLinks: 0,
    });
    (patchBusinessProcessLinks as jest.Mock).mockImplementation(
      async (_id, { add }: { add: { entity: { id: string } }[] }) => {
        if (add.some(({ entity }) => entity.id === 't1000')) {
          throw { response: { status: 403 } };
        }

        return { links: [] };
      }
    );

    const { failed } = await duplicateBusinessProcess(source, {
      owner: OWNER,
      startEventName: 'Start',
    });

    expect(
      (patchBusinessProcessLinks as jest.Mock).mock.calls
        .slice(0, 3)
        .map(([, { add }]) => add.length)
    ).toEqual([1000, 1000, 500]);
    expect(failed).toEqual([link('Task_1000', 't1000')]);
  });
});

describe('importAsNewDraft owner report', () => {
  const importOwnedBy = (owner: string) =>
    importAsNewDraft(
      {
        processId: 'Process_import',
        owner,
        xml: SOURCE_XML,
        assets: [],
        summary: { elements: 1, flows: 0, links: 0 },
      } as never,
      { id: 'me', type: 'user' },
      'Imported'
    );

  it('reports an owner the draft could not get, and still creates the draft', async () => {
    (getTeamByName as jest.Mock).mockResolvedValue({
      id: 'team-2',
      teamType: TeamType.Department,
    });
    (getUserByName as jest.Mock).mockRejectedValue(new Error('404'));

    const outcome = await importOwnedBy('sales');

    expect(outcome.businessProcess.name).toBe('Process_import');
    expect(outcome.unresolvedOwner).toBe('sales');
    expect(hasImportIssues(outcome)).toBe(true);
  });

  it('reports nothing about an owner the draft got', async () => {
    (getTeamByName as jest.Mock).mockRejectedValue(new Error('404'));
    (getUserByName as jest.Mock).mockResolvedValue({ id: 'u9' });

    const outcome = await importOwnedBy('ann');

    expect(outcome.unresolvedOwner).toBeUndefined();
    expect(hasImportIssues(outcome)).toBe(false);
  });
});

describe('importAsNewDraft links', () => {
  it('links more than 1000 imported assets in requests of at most 1000', async () => {
    (getEntityByFqnUtil as jest.Mock).mockImplementation(
      async (_type, fqn: string) => ({ id: `id-${fqn}` })
    );
    (patchBusinessProcessLinks as jest.Mock).mockResolvedValue({ links: [] });
    const assets = Array.from({ length: 1001 }, (_, i) => ({
      elementId: `Task_${i}`,
      type: 'table',
      fullyQualifiedName: `db.t${i}`,
    }));

    const outcome = await importAsNewDraft(
      {
        processId: 'Process_import',
        xml: SOURCE_XML,
        assets,
        summary: { elements: 1, flows: 0, links: 1001 },
      } as never,
      { id: 'me', type: 'user' },
      'Imported'
    );

    const calls = (patchBusinessProcessLinks as jest.Mock).mock.calls;

    expect(calls.map(([id, { add }]) => [id, add.length])).toEqual([
      ['id-Process_import', 1000],
      ['id-Process_import', 1],
    ]);
    expect(calls[1][1].add[0]).toEqual({
      elementId: 'Task_1000',
      entity: { id: 'id-db.t1000', type: 'table' },
    });
    expect(outcome).toMatchObject({ unresolved: [], refused: [] });
  });
});

describe('importAsNewDraft owner', () => {
  const imported = (owner: string) => ({
    processId: 'Process_import',
    owner,
    xml: SOURCE_XML,
    assets: [],
    summary: { elements: 1, flows: 0, links: 0 },
  });
  const importer = { id: 'me', type: 'user' };
  const ownersCreatedWith = async (owner: string) => {
    await importAsNewDraft(imported(owner) as never, importer, 'Imported');

    return (createBusinessProcess as jest.Mock).mock.calls[0][0].owners;
  };

  it('owns the draft with a Group team the file names, beside the importer', async () => {
    (getTeamByName as jest.Mock).mockResolvedValue({
      id: 'team-1',
      teamType: TeamType.Group,
    });

    expect(await ownersCreatedWith('finance')).toEqual([
      { id: 'team-1', type: 'team' },
      importer,
    ]);
  });

  it('leaves out a team the server would refuse as an owner and still creates the draft', async () => {
    (getTeamByName as jest.Mock).mockResolvedValue({
      id: 'team-2',
      teamType: TeamType.Department,
    });
    (getUserByName as jest.Mock).mockRejectedValue(new Error('404'));

    expect(await ownersCreatedWith('sales')).toEqual([importer]);
  });

  it('falls back to a user of that name', async () => {
    (getTeamByName as jest.Mock).mockRejectedValue(new Error('404'));
    (getUserByName as jest.Mock).mockResolvedValue({ id: 'u9' });

    expect(await ownersCreatedWith('ann')).toEqual([
      { id: 'u9', type: 'user' },
      importer,
    ]);
  });
});
