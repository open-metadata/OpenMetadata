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
import { patchBusinessProcessLinks } from '../../../../rest/businessProcessAPI';
import {
  MAX_NARROWING_REQUESTS,
  patchBusinessProcessLinksInParts,
} from './draftLinks.utils';

jest.mock('../../../../rest/businessProcessAPI');

describe('a link change of more than 1000 links', () => {
  const link = (i: number) => ({
    elementId: `Task_${i}`,
    entity: { id: `t-${i}`, type: 'table' },
  });
  const links = (from: number, count: number) =>
    Array.from({ length: count }, (_, i) => link(from + i));
  const sent = () =>
    (patchBusinessProcessLinks as jest.Mock).mock.calls.map(([, change]) => ({
      add: change.add?.length ?? 0,
      remove: change.remove?.length ?? 0,
    }));

  it('goes out as requests of at most 1000 links, removals first, each response handed on', async () => {
    (patchBusinessProcessLinks as jest.Mock)
      .mockResolvedValueOnce({ links: [], linksRevision: 1 })
      .mockResolvedValueOnce({ links: [], linksRevision: 2 })
      .mockResolvedValueOnce({ links: [], linksRevision: 3 });
    const revisions: (number | undefined)[] = [];

    await patchBusinessProcessLinksInParts(
      'pm-1',
      { add: links(0, 2000), remove: links(5000, 500) },
      { onStored: ({ linksRevision }) => revisions.push(linksRevision) }
    );

    expect(sent()).toEqual([
      { add: 500, remove: 500 },
      { add: 1000, remove: 0 },
      { add: 500, remove: 0 },
    ]);
    expect(
      (patchBusinessProcessLinks as jest.Mock).mock.calls[0][1].remove[0]
    ).toEqual(link(5000));
    expect(revisions).toEqual([1, 2, 3]);
  });

  it('stops at the first refused request when the caller takes no refusals', async () => {
    (patchBusinessProcessLinks as jest.Mock)
      .mockResolvedValueOnce({ links: [], linksRevision: 1 })
      .mockRejectedValueOnce(new Error('403'));

    await expect(
      patchBusinessProcessLinksInParts(
        'pm-1',
        { add: links(0, 2500) },
        { onStored: jest.fn() }
      )
    ).rejects.toThrow('403');
    expect(sent()).toEqual([
      { add: 1000, remove: 0 },
      { add: 1000, remove: 0 },
    ]);
  });
});

describe('a refused link among many', () => {
  const link = (i: number) => ({
    elementId: `Task_${i}`,
    entity: { id: `t-${i}`, type: 'table' },
  });
  const links = (count: number) =>
    Array.from({ length: count }, (_, i) => link(i));
  const ids = (items: { entity: { id: string } }[]) =>
    items.map(({ entity }) => entity.id).sort();
  const requests = () =>
    (patchBusinessProcessLinks as jest.Mock).mock.calls.length;

  /** a server that refuses with `status` any part naming a link `isRefused` picks, and stores the rest */
  const serverRefusing = (isRefused: (id: string) => boolean, status = 403) => {
    const stored: string[] = [];
    (patchBusinessProcessLinks as jest.Mock).mockImplementation(
      async (_id, { add = [] }: { add?: { entity: { id: string } }[] }) => {
        if (add.some(({ entity }) => isRefused(entity.id))) {
          throw { response: { status } };
        }
        stored.push(...add.map(({ entity }) => entity.id));

        return { links: [], linksRevision: stored.length };
      }
    );

    return stored;
  };
  const send = async (count: number) => {
    const refused: string[] = [];
    await patchBusinessProcessLinksInParts(
      'pm-1',
      { add: links(count) },
      { onRefused: ({ add = [] }) => refused.push(...ids(add)) }
    );

    return refused.sort();
  };

  beforeEach(() => (patchBusinessProcessLinks as jest.Mock).mockReset());

  it('stores the 19 links it may and reports only the one it may not', async () => {
    const stored = serverRefusing((id) => id === 't-7');

    expect(await send(20)).toEqual(['t-7']);
    expect(stored.sort()).toEqual(ids(links(20)).filter((id) => id !== 't-7'));
  });

  it('finds one refused link among 2500 with about 2·log2(1000) more requests', async () => {
    const stored = serverRefusing((id) => id === 't-1500');

    expect(await send(2500)).toEqual(['t-1500']);
    expect(stored).toHaveLength(2499);
    expect(requests()).toBeLessThanOrEqual(3 + 20);
  });

  it('stops halving at the request budget when the server refuses every link', async () => {
    serverRefusing(() => true);

    const refused = await send(2500);

    expect(requests()).toBe(3 + MAX_NARROWING_REQUESTS);
    expect(refused).toEqual(ids(links(2500)));
  });

  it('halves nothing after a failure that is not about a link, and reports the rest', async () => {
    serverRefusing(() => true, 409);

    const refused = await send(2500);

    expect(requests()).toBe(1);
    expect(refused).toEqual(ids(links(2500)));
  });
});
