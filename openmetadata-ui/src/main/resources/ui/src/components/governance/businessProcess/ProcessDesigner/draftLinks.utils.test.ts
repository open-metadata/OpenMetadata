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
import { patchBusinessProcessLinksInParts } from './draftLinks.utils';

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

  it('hands each refused request on and still sends the rest, never one link at a time', async () => {
    (patchBusinessProcessLinks as jest.Mock)
      .mockRejectedValueOnce(new Error('403'))
      .mockResolvedValue({ links: [], linksRevision: 1 });
    const refused: number[] = [];

    await patchBusinessProcessLinksInParts(
      'pm-1',
      { add: links(0, 5000) },
      { onRefused: ({ add = [] }) => refused.push(add.length) }
    );

    expect(sent()).toHaveLength(5);
    expect(refused).toEqual([1000]);
  });
});
