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
  getNodeOptionSubtitle,
  getVisibleOptions,
  splitFqnParts,
} from './LineageSearchSelect.utils';

describe('LineageSearchSelect.utils', () => {
  describe('splitFqnParts', () => {
    it('splits dot-separated segments while keeping quoted dots intact', () => {
      expect(
        splitFqnParts('"Prod.Data".db_main.schema_1.view_dim_countries')
      ).toEqual(['Prod.Data', 'db_main', 'schema_1', 'view_dim_countries']);
    });

    it('returns an empty list for an empty FQN', () => {
      expect(splitFqnParts('')).toEqual([]);
    });
  });

  describe('getNodeOptionSubtitle', () => {
    it('shows parent hierarchy when displayName matches name', () => {
      expect(
        getNodeOptionSubtitle({
          fullyQualifiedName: 'Prod Data.project.DW_Main.View_Dim_Countries',
          name: 'View_Dim_Countries',
        })
      ).toBe('Prod Data › project › DW_Main');
    });

    it('shows the full FQN path when displayName differs from technical name', () => {
      expect(
        getNodeOptionSubtitle({
          fullyQualifiedName:
            'Looker.model.finance_view_dim_countries_entities_view',
          name: 'finance_view_dim_countries_entities_view',
          displayName: 'view_dim_countries_entities',
        })
      ).toBe('Looker › model › finance_view_dim_countries_entities_view');
    });

    it('returns undefined for a single-segment FQN without distinct displayName', () => {
      expect(
        getNodeOptionSubtitle({
          fullyQualifiedName: 'test1',
          name: 'test1',
        })
      ).toBeUndefined();
    });
  });

  describe('getVisibleOptions', () => {
    const options = [
      { id: 'Looker.model.finance_view', label: 'view_dim_countries' },
      { id: 'Prod.DW_Main.Orders', label: 'Orders' },
    ];

    it('matches options by label or FQN case-insensitively', () => {
      expect(getVisibleOptions(options, 'FINANCE')).toEqual([options[0]]);
      expect(getVisibleOptions(options, 'dw_main')).toEqual([options[1]]);
      expect(getVisibleOptions(options, 'view_dim')).toEqual([options[0]]);
    });
  });
});
