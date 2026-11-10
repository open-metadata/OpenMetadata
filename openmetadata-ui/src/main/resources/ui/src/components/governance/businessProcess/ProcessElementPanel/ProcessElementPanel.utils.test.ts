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
import { EntityReference } from '../../../../generated/entity/type';
import { diffLinks, getLinkPickerGroups } from './ProcessElementPanel.utils';

const table = (id: string): EntityReference => ({
  id,
  type: 'table',
  name: id,
  fullyQualifiedName: `db.${id}`,
});

describe('ProcessElementPanel.utils', () => {
  it('diffLinks reports what a picker added and removed, as id and type only', () => {
    expect(
      diffLinks('DS_1', [table('a'), table('b')], [table('b'), table('c')])
    ).toEqual({
      add: [{ elementId: 'DS_1', entity: { id: 'c', type: 'table' } }],
      remove: [{ elementId: 'DS_1', entity: { id: 'a', type: 'table' } }],
    });
  });

  it('getLinkPickerGroups sorts the server-provided entity types into pickers', () => {
    const groups = getLinkPickerGroups(
      [
        { kind: 'dataStore', entityTypes: ['table', 'topic'] },
        { kind: 'callActivity', entityTypes: ['businessProcess'] },
        { kind: 'lane', entityTypes: ['user', 'team'] },
      ],
      'lane'
    );

    expect(groups).toEqual({
      assetIndexes: [],
      canLinkProcesses: false,
      canLinkUsers: true,
      canLinkTeams: true,
    });
    expect(
      getLinkPickerGroups(
        [{ kind: 'dataStore', entityTypes: ['table', 'topic'] }],
        'dataStore'
      ).assetIndexes
    ).toEqual(['table', 'topic']);
  });
});
