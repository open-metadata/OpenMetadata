/*
 *  Copyright 2025 Collate.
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
import { AssetsOfEntity } from '../../enums/Assets.enum';
import { EntityType } from '../../enums/entity.enum';
import { getContextFileByFqn, updateContextFile } from '../../rest/assetAPI';
import {
  getAPIfromSource,
  getEntityAPIfromSource,
  getEntityTypeString,
} from './AssetsUtils';

jest.mock('../../rest/assetAPI', () => ({
  getContextFileByFqn: jest.fn(),
  updateContextFile: jest.fn(),
}));

describe('Context Center document APIs', () => {
  it('reads a document by FQN and patches it by id for the domain section', async () => {
    const patch = [{ op: 'add' as const, path: '/domains/0', value: {} }];

    await getEntityAPIfromSource(EntityType.CONTEXT_FILE)('doc.md', {
      fields: 'domains',
    });
    await getAPIfromSource(EntityType.CONTEXT_FILE)('id-1', patch);

    expect(getContextFileByFqn).toHaveBeenCalledWith('doc.md', {
      fields: 'domains',
    });
    expect(updateContextFile).toHaveBeenCalledWith('id-1', patch);
  });
});

describe('getEntityTypeString', () => {
  it('should return the specific noun key for mapped asset entity types', () => {
    expect(getEntityTypeString(AssetsOfEntity.GLOSSARY)).toBe(
      'label.glossary-term-lowercase'
    );
    expect(getEntityTypeString(AssetsOfEntity.DOMAIN)).toBe(
      'label.domain-lowercase'
    );
    expect(getEntityTypeString(AssetsOfEntity.TAG)).toBe('label.tag-lowercase');
  });

  it('should return the team noun for TEAM and not fall back to the data product noun', () => {
    expect(getEntityTypeString(AssetsOfEntity.TEAM)).toBe(
      'label.team-lowercase'
    );
    expect(getEntityTypeString(AssetsOfEntity.TEAM)).not.toBe(
      'label.data-product-lowercase'
    );
  });

  it('should fall back to the data product noun for unmapped types', () => {
    expect(getEntityTypeString(AssetsOfEntity.DATA_PRODUCT)).toBe(
      'label.data-product-lowercase'
    );
  });
});
