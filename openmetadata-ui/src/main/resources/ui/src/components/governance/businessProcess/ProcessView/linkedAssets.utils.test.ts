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
import { TFunction } from 'i18next';
import { BusinessProcessLinks } from '../../../../generated/api/data/businessProcessLinks';
import {
  countTests,
  groupAssetLinks,
  healthNote,
  healthOf,
  LinkedAsset,
  marksByElement,
} from './linkedAssets.utils';

const t = ((key: string, options?: object) =>
  options ? `${key} ${JSON.stringify(options)}` : key) as TFunction;

const entity = (id: string, type = 'table') => ({
  id,
  type,
  name: id,
  fullyQualifiedName: `svc.db.${id}`,
});
const asset = (
  id: string,
  facts: Partial<LinkedAsset> = {},
  elementIds = ['Task_1']
): LinkedAsset => ({ entity: entity(id), elementIds, ...facts });

describe('healthOf and healthNote', () => {
  it('fails an asset with a failing test, even when it also has no owner', () => {
    const orders = asset('orders', {
      tests: { failed: 2, total: 14 },
      hasOwner: false,
    });

    expect(healthOf(orders)).toBe('fail');
    expect(healthNote(orders, t)).toBe(
      'message.bpmn-tests-failing {"failed":2,"total":14}'
    );
  });

  it('warns about an asset with no owner and no failing test', () => {
    const users = asset('users', {
      tests: { failed: 0, total: 3 },
      hasOwner: false,
    });

    expect(healthOf(users)).toBe('warn');
    expect(healthNote(users, t)).toBe('message.bpmn-no-owner-assigned');
  });

  it('passes an owned asset, saying whether it has tests at all', () => {
    expect(
      healthNote(
        asset('a', { tests: { failed: 0, total: 3 }, hasOwner: true }),
        t
      )
    ).toBe('message.bpmn-tests-passing');
    expect(healthNote(asset('b', { hasOwner: true }), t)).toBe(
      'message.bpmn-no-quality-tests'
    );
  });

  it('does not flag an asset whose owner the catalog could not report', () => {
    expect(healthOf(asset('unknown'))).toBe('pass');
  });
});

describe('groupAssetLinks', () => {
  it('names each live data asset once, with every element that links it', () => {
    const links = {
      links: [
        { elementId: 'Task_1', entity: entity('orders') },
        { elementId: 'Task_2', entity: entity('orders') },
        { elementId: 'Task_2', entity: entity('orders') },
        { elementId: 'Task_3', entity: entity('gone'), deleted: true },
        { elementId: 'Task_3', entity: entity('lost'), dangling: true },
        { elementId: 'Task_3', entity: entity('jane', 'user') },
        { elementId: 'Task_3', entity: entity('other', 'businessProcess') },
      ],
    } as unknown as BusinessProcessLinks;

    expect(
      groupAssetLinks(links).map(({ entity, elementIds }) => [
        entity.id,
        elementIds,
      ])
    ).toEqual([['orders', ['Task_1', 'Task_2']]]);
  });
});

describe('countTests', () => {
  it('sums the test cases of each asset and counts the failed ones, as the report spells them', () => {
    expect(
      countTests([
        {
          originEntityFQN: 'svc.db.orders',
          'testCaseResult.testCaseStatus': 'success',
          document_count: '12',
        },
        {
          originEntityFQN: 'svc.db.orders',
          'testCaseResult.testCaseStatus': 'failed',
          document_count: '2',
        },
        {
          originEntityFQN: 'svc.db.users',
          'testCaseResult.testCaseStatus': 'aborted',
          document_count: '1',
        },
      ])
    ).toEqual({
      'svc.db.orders': { failed: 2, total: 14 },
      'svc.db.users': { failed: 0, total: 1 },
    });
  });
});

describe('marksByElement', () => {
  it('rings each step by its worst asset and lists its assets in link order', () => {
    const marks = marksByElement([
      asset('orders', { hasOwner: true }, ['Task_1', 'Task_2']),
      asset('stock', { tests: { failed: 1, total: 4 } }, ['Task_2']),
    ]);

    expect([...marks]).toEqual([
      [
        'Task_1',
        {
          health: 'pass',
          assets: [{ id: 'orders', name: 'orders', health: 'pass' }],
        },
      ],
      [
        'Task_2',
        {
          health: 'fail',
          assets: [
            { id: 'orders', name: 'orders', health: 'pass' },
            { id: 'stock', name: 'stock', health: 'fail' },
          ],
        },
      ],
    ]);
  });
});
