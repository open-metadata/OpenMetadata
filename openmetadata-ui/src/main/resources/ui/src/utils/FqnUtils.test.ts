/*
 *  Copyright 2023 Collate.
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
  getChildPathFromFQN,
  getParentPathFromFQN,
  getTableFQNFromColumnFQN,
} from './FqnUtils';

describe('FqnUtils', () => {
  describe('getTableFQNFromColumnFQN', () => {
    it('should return the table FQN from a column FQN', () => {
      const columnFQN = 'service.database.schema.table.column';
      const tableFQN = getTableFQNFromColumnFQN(columnFQN);

      expect(tableFQN).toBe('service.database.schema.table');
    });

    it('should return the table FQN as it is if table FQN is provided', () => {
      const tableFQN = 'service.database.schema.table';
      const result = getTableFQNFromColumnFQN(tableFQN);

      expect(result).toBe(tableFQN);
    });
  });

  describe('getChildPathFromFQN', () => {
    it('returns the path of a nested column inside its entity', () => {
      expect(
        getChildPathFromFQN('svc.model.Orders.customer_id', 'svc.model')
      ).toBe('Orders.customer_id');
    });

    it('returns the leaf name for a top-level column', () => {
      expect(getChildPathFromFQN('svc.db.sch.tbl.id', 'svc.db.sch.tbl')).toBe(
        'id'
      );
    });

    it('keeps quotes on names containing the separator', () => {
      expect(
        getChildPathFromFQN('svc.model."Order.Lines".qty', 'svc.model')
      ).toBe('"Order.Lines".qty');
    });

    it('falls back to the leaf name when the entity is unknown or unrelated', () => {
      expect(getChildPathFromFQN('svc.model.Orders.customer_id')).toBe(
        'customer_id'
      );
      expect(
        getChildPathFromFQN('svc.model.Orders.customer_id', 'other.model')
      ).toBe('customer_id');
    });
  });

  describe('getParentPathFromFQN', () => {
    it('returns every parent of a deeply nested column', () => {
      expect(
        getParentPathFromFQN(
          'svc.model.Region.Country.State.City.id',
          'svc.model'
        )
      ).toBe('Region.Country.State.City');
    });

    it('is empty for a top-level or unrelated column', () => {
      expect(getParentPathFromFQN('svc.model.id', 'svc.model')).toBe('');
      expect(getParentPathFromFQN('svc.model.Orders.id', 'other')).toBe('');
      expect(getParentPathFromFQN('svc.model.Orders.id')).toBe('');
    });
  });
});
