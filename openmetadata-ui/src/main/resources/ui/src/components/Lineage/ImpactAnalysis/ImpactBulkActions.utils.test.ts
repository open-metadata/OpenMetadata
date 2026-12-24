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
import { addAssetsToTags, getTagByFqn } from '../../../rest/tagAPI';
import { getEntityByFqnUtil } from '../../../utils/EntityByFqnUtils';
import entityUtilClassBase from '../../../utils/EntityUtilClassBase';
import { makeRow } from './ImpactAnalysis.fixtures';
import {
  addTags,
  deprecate,
  setOwners,
  setTier,
} from './ImpactBulkActions.utils';

jest.mock('../../../rest/tagAPI');
jest.mock('../../../utils/EntityByFqnUtils');

const patch = jest.fn();
const { asset } = makeRow('daily', 1);

describe('changes to the selected assets', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    jest.spyOn(entityUtilClassBase, 'getEntityPatchAPI').mockReturnValue(patch);
  });

  it('replaces the owners, whatever they were', async () => {
    await setOwners([{ id: 'ana-id', type: 'user', name: 'ana' }])(asset);

    expect(patch).toHaveBeenCalledWith('daily-id', [
      { op: 'add', path: '/owners', value: [{ id: 'ana-id', type: 'user' }] },
    ]);
  });

  it('marks an asset as deprecated', async () => {
    await deprecate(asset);

    expect(patch).toHaveBeenCalledWith('daily-id', [
      { op: 'add', path: '/entityStatus', value: 'Deprecated' },
    ]);
  });

  it('keeps the other tags when it sets the tier', async () => {
    (getEntityByFqnUtil as jest.Mock).mockResolvedValue({
      tags: [{ tagFQN: 'PII.Sensitive' }, { tagFQN: 'Tier.Tier3' }],
    });
    await setTier()(asset);

    expect(patch).toHaveBeenCalledWith('daily-id', [
      { op: 'add', path: '/tags', value: [{ tagFQN: 'PII.Sensitive' }] },
    ]);
  });

  it('adds a tag to every asset in one request', async () => {
    (getTagByFqn as jest.Mock).mockResolvedValue({ id: 'pii-id' });
    await addTags(
      [{ tagFQN: 'PII.Sensitive' } as never],
      [asset, makeRow('report', 2).asset]
    );

    expect(addAssetsToTags).toHaveBeenCalledWith('pii-id', [
      { id: 'daily-id', type: 'table' },
      { id: 'report-id', type: 'table' },
    ]);
  });
});
