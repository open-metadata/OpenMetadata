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

import { EntityType } from '../../../enums/entity.enum';
import { DEFAULT_ENTITY_PERMISSION } from '../../../utils/PermissionsUtils';
import {
  canLinkContextToEntity,
  canLinkDocumentsToEntity,
  getLinkChanges,
} from './KnowledgePages.utils';

const EDIT = { ...DEFAULT_ENTITY_PERMISSION, EditAll: true };

describe('canLinkContextToEntity', () => {
  it('needs EditAll on both the entity and the linked item', () => {
    expect(
      canLinkContextToEntity({
        entityType: EntityType.TABLE,
        entityPermissions: EDIT,
        contextPermissions: EDIT,
      })
    ).toBe(true);
    expect(
      canLinkContextToEntity({
        entityType: EntityType.TABLE,
        entityPermissions: EDIT,
        contextPermissions: DEFAULT_ENTITY_PERMISSION,
      })
    ).toBe(false);
  });

  it('refuses domains, data products and deleted entities', () => {
    [EntityType.DOMAIN, EntityType.DATA_PRODUCT].forEach((entityType) =>
      expect(
        canLinkContextToEntity({
          entityType,
          entityPermissions: EDIT,
          contextPermissions: EDIT,
        })
      ).toBe(false)
    );

    expect(
      canLinkContextToEntity({
        entityType: EntityType.TABLE,
        entityPermissions: EDIT,
        contextPermissions: EDIT,
        deleted: true,
      })
    ).toBe(false);
  });
});

describe('canLinkDocumentsToEntity', () => {
  const linkable = {
    entityPermissions: EDIT,
    contextPermissions: EDIT,
    hasLoadError: false,
  };

  it.each([
    EntityType.TABLE,
    EntityType.AI_APPLICATION,
    EntityType.AI_SKILL,
    EntityType.LLM_MODEL,
    EntityType.MCP_SERVER,
    EntityType.PROMPT_TEMPLATE,
  ])('allows a document to be linked to a %s', (entityType) => {
    expect(canLinkDocumentsToEntity({ ...linkable, entityType })).toBe(true);
  });

  it('excludes glossary terms from document links', () => {
    expect(
      canLinkDocumentsToEntity({
        ...linkable,
        entityType: EntityType.GLOSSARY_TERM,
      })
    ).toBe(false);
  });

  it('offers nothing over a document list that failed to load', () => {
    expect(
      canLinkDocumentsToEntity({
        ...linkable,
        entityType: EntityType.TABLE,
        hasLoadError: true,
      })
    ).toBe(false);
  });
});

describe('getLinkChanges', () => {
  it('links the newly picked and unlinks the dropped', () => {
    expect(getLinkChanges(['a', 'b'], new Set(['b', 'c']))).toEqual({
      toLink: ['c'],
      toUnlink: ['a'],
    });
  });

  it('changes nothing when the pick matches the list', () => {
    expect(getLinkChanges(['a'], new Set(['a']))).toEqual({
      toLink: [],
      toUnlink: [],
    });
  });
});
