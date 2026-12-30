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
import { EntityTabs, EntityType } from '../../../enums/entity.enum';
import entityUtilClassBase from '../../EntityUtilClassBase';
import {
  COLUMN_HOVER_CARD_CONFIG,
  TABLE_HOVER_CARD_CONFIG,
} from './hoverCard.configs';
import type { HoverCardConfig } from './hoverCard.types';
import { getHoverCardViewMoreHref } from './hoverCardViewMore.utils';

const TABLE_FQN = 'sample_data.ecommerce_db.shopify.dim_address';

describe('getHoverCardViewMoreHref', () => {
  afterEach(() => {
    jest.restoreAllMocks();
  });

  it('opens a table page', () => {
    expect(
      getHoverCardViewMoreHref(
        EntityType.TABLE,
        TABLE_FQN,
        TABLE_HOVER_CARD_CONFIG as HoverCardConfig
      )
    ).toBe(entityUtilClassBase.getEntityLink(EntityType.TABLE, TABLE_FQN));
  });

  it("opens a column's table on its schema tab, not a table route for the column", () => {
    const href = getHoverCardViewMoreHref(
      EntityType.TABLE_COLUMN,
      `${TABLE_FQN}.zip`,
      COLUMN_HOVER_CARD_CONFIG as HoverCardConfig
    );

    expect(href).toBe(
      entityUtilClassBase.getEntityLink(
        EntityType.TABLE,
        TABLE_FQN,
        EntityTabs.SCHEMA
      )
    );
    expect(href).not.toContain('dim_address.zip');
  });

  it('keeps a quoted table name whole', () => {
    expect(
      getHoverCardViewMoreHref(
        EntityType.TABLE_COLUMN,
        'svc.db.schema."my.table".col',
        COLUMN_HOVER_CARD_CONFIG as HoverCardConfig
      )
    ).toBe(
      entityUtilClassBase.getEntityLink(
        EntityType.TABLE,
        'svc.db.schema."my.table"',
        EntityTabs.SCHEMA
      )
    );
  });

  it('gives a configured type View more through getEntityLink, which a downstream build overrides', () => {
    jest.spyOn(entityUtilClassBase, 'hasEntityLink').mockReturnValue(false);
    jest
      .spyOn(entityUtilClassBase, 'getEntityLink')
      .mockReturnValueOnce('/ai-automation/agent.one');

    expect(
      getHoverCardViewMoreHref('aiAutomation', 'agent.one', {
        fields: '',
        toCard: jest.fn(),
      })
    ).toBe('/ai-automation/agent.one');
  });

  it('gives no View more for a type with no page', () => {
    expect(
      getHoverCardViewMoreHref('notAnEntityType', 'a.b', undefined)
    ).toBeUndefined();
  });
});
