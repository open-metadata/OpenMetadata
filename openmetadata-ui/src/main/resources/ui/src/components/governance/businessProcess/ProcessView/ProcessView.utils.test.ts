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
import { BusinessProcess } from '../../../../generated/entity/data/businessProcess';
import { BpmnModel } from '../ProcessCanvas/bpmn.types';
import { LinkedAsset } from './linkedAssets.utils';
import {
  healthHint,
  processSubtitle,
  publishedVersions,
  quoteStepNames,
  stepOf,
} from './ProcessView.utils';

const t = ((key: string, options?: object) =>
  options ? `${key} ${JSON.stringify(options)}` : key) as TFunction;

const asset = (id: string, facts: Partial<LinkedAsset> = {}): LinkedAsset => ({
  entity: { id, type: 'table' },
  elementIds: ['Task_1'],
  ...facts,
});

describe('processSubtitle', () => {
  it('joins the domain, owner and process type that are set', () => {
    expect(
      processSubtitle(
        {
          domains: [{ id: 'd', type: 'domain', displayName: 'Finance' }],
          owners: [{ id: 'u', type: 'user', name: 'jane' }],
          processCategory: 'Core',
        } as BusinessProcess,
        t
      )
    ).toBe(
      'Finance · jane · label.category-process {"category":"label.process-category-core"}'
    );
    expect(processSubtitle({} as BusinessProcess, t)).toBe('');
  });
});

describe('healthHint', () => {
  it('says how many linked assets need attention, all pass, or none are linked', () => {
    expect(
      healthHint([asset('a', { hasOwner: false }), asset('b'), asset('c')], t)
    ).toBe('message.bpmn-health-need-attention {"flagged":1,"total":3}');
    expect(healthHint([asset('a'), asset('b')], t)).toBe(
      'message.bpmn-health-all-passing {"total":2}'
    );
    expect(healthHint([], t)).toBe('message.bpmn-health-no-assets');
  });
});

describe('quoteStepNames', () => {
  it('quotes each step name for running text', () => {
    expect(quoteStepNames(['Validate order', 'Ship'])).toBe(
      '“Validate order”, “Ship”'
    );
  });
});

describe('publishedVersions', () => {
  it('lists each publish at the version that first carried its revision, newest first, the newest live', () => {
    const history = {
      versions: [
        {
          version: 0.4,
          document: { revision: 2 },
          updatedAt: 40,
          updatedBy: 'ana',
        },
        {
          version: 0.3,
          document: { revision: 1 },
          updatedAt: 30,
          updatedBy: 'bo',
        },
        {
          version: 0.2,
          document: { revision: 1 },
          updatedAt: 20,
          updatedBy: 'bo',
        },
        { version: 0.1, updatedAt: 10, updatedBy: 'bo' },
      ].map((v) => JSON.stringify(v)),
    } as never;

    expect(publishedVersions(history)).toEqual([
      {
        version: 0.4,
        label: 'v2',
        isLive: true,
        publishedAt: 40,
        publishedBy: 'ana',
      },
      {
        version: 0.2,
        label: 'v1',
        isLive: false,
        publishedAt: 20,
        publishedBy: 'bo',
      },
    ]);
  });
});

describe('stepOf', () => {
  const model = {
    shapes: new Map([
      ['Task_1', { id: 'Task_1', kind: 'task' }],
      ['Lane_1', { id: 'Lane_1', kind: 'lane' }],
    ]),
  } as unknown as BpmnModel;

  it('names the selected step, but not a lane or nothing', () => {
    expect(stepOf(model, 'Task_1')?.id).toBe('Task_1');
    expect(stepOf(model, 'Lane_1')).toBeUndefined();
    expect(stepOf(model, 'Missing')).toBeUndefined();
  });
});
