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
import { TeamType } from '../../../../generated/entity/teams/team';
import { getTeamByName } from '../../../../rest/teamsAPI';
import { getUserByName } from '../../../../rest/userAPI';
import { parseBpmnXml } from '../ProcessCanvas/bpmnParse.utils';
import {
  copyDisplayName,
  createBusinessProcessDraft,
  duplicateBusinessProcess,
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
        displayName: 'Order to Cash (copy)',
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

  it('reports the links the server refuses one by one', async () => {
    (getBusinessProcessLinks as jest.Mock).mockResolvedValue({
      links: [link('StartEvent_1', 'ok'), link('StartEvent_1', 'bad')],
      hiddenLinks: 0,
    });
    (patchBusinessProcessLinks as jest.Mock).mockImplementation(
      async (_id, { add }) => {
        if (add.length > 1 || add[0].entity.id === 'bad') {
          throw new Error('refused');
        }
      }
    );

    const { failed } = await duplicateBusinessProcess(source, {
      owner: OWNER,
      startEventName: 'Start',
    });

    expect(failed.map((f) => f.entity.id)).toEqual(['bad']);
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
