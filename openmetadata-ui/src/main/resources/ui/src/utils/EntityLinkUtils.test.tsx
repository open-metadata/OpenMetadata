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
import { EntityTabs, EntityType } from '../enums/entity.enum';
import { getEntityLinkFromType } from './EntityLinkUtils';
import { getEntityDetailsPath } from './RouterUtils';

jest.mock('./RouterUtils', () => ({
  getDataQualityPagePath: jest.fn(),
  getDomainPath: jest.fn(),
  getSettingPath: jest.fn(),
  getServiceDetailsPath: jest.fn(),
  getEntityDetailsPath: jest.fn(),
}));

describe('EntityLinkUtils unit tests', () => {
  describe('getEntityLinkFromType', () => {
    it('should trigger case for entity type TestSuite', () => {
      const fqn = 'test/testSuite';

      getEntityLinkFromType(fqn, EntityType.TEST_SUITE);

      expect(getEntityDetailsPath).toHaveBeenCalledWith(
        EntityType.TABLE,
        fqn,
        EntityTabs.PROFILER
      );
    });

    it('opens the document preview with an encoded Context Center file id', () => {
      expect(
        getEntityLinkFromType('guide.pdf', EntityType.CONTEXT_FILE, {
          name: 'guide.pdf',
          entityType: EntityType.CONTEXT_FILE,
          id: 'file/123 & draft',
        })
      ).toBe('/context-center/documents?document=file%2F123%20%26%20draft');
    });

    it('opens the documents list for a Context Center file hit without an id', () => {
      expect(
        getEntityLinkFromType('guide.pdf', EntityType.CONTEXT_FILE, {
          name: 'guide.pdf',
          entityType: EntityType.CONTEXT_FILE,
        })
      ).toBe('/context-center/documents');
    });
  });
});
