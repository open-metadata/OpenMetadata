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

import { EdgeDetails } from '../../../../interface/lineage.interface';
import { getLineageSide } from './catalogItem.utils';

const edge = (name: string, type = 'table'): EdgeDetails => ({
  fromEntity: { id: name, type, fullyQualifiedName: name },
  toEntity: { id: 'item', type: 'table', fullyQualifiedName: 'item' },
});

describe('getLineageSide', () => {
  it('names the first item and counts the others once each', () => {
    expect(
      getLineageSide(
        { a: edge('raw'), b: edge('raw'), c: edge('ref') },
        'fromEntity'
      )
    ).toEqual({ name: 'raw', isMetric: false, others: 1 });
  });

  it('tells a metric from data', () => {
    expect(getLineageSide({ a: edge('rate', 'metric') }, 'fromEntity')).toEqual(
      {
        name: 'rate',
        isMetric: true,
        others: 0,
      }
    );
  });

  it('has no name when nothing is there', () => {
    expect(getLineageSide({}, 'toEntity')).toEqual({
      name: undefined,
      isMetric: false,
      others: 0,
    });
  });
});
