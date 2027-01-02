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
import { AxiosError } from 'axios';
import { applyPatch, deepClone } from 'fast-json-patch';
import { TFunction } from 'i18next';
import { EntityType } from '../enums/entity.enum';
import { TagLabel } from '../generated/type/tagLabel';
import {
  compareGuardingTags,
  mergeEntityStateUpdate,
  updateEntityField,
} from './EntityUpdateUtils';
import entityUtilClassBase from './EntityUtilClassBase';
import * as EntityValidationUtils from './EntityValidationUtils';
import * as ToastUtils from './ToastUtils';

const mockedEntityValidationUtils = EntityValidationUtils as jest.Mocked<
  typeof EntityValidationUtils
>;

jest.mock('./EntityUtilClassBase');
jest.mock('./EntityValidationUtils');
jest.mock('./ToastUtils', () => ({
  showErrorToast: jest.fn(),
  showSuccessToast: jest.fn(),
}));

describe('EntityUpdateUtils', () => {
  const mockT = ((key: string) => key) as TFunction;
  const mockPatchAPI = jest.fn();

  beforeEach(() => {
    jest.clearAllMocks();
    (entityUtilClassBase.getEntityPatchAPI as jest.Mock).mockReturnValue(
      mockPatchAPI
    );
  });

  describe('updateEntityField', () => {
    const validEntityId = '123e4567-e89b-12d3-a456-426614174000';
    const entityType = EntityType.TABLE;
    const fieldName = 'tags';
    const currentValue = [{ name: 'tag1' }];
    const newValue = [{ name: 'tag1' }, { name: 'tag2' }];
    const entityLabel = 'Tags';

    it('should return failure when entity ID validation fails', async () => {
      mockedEntityValidationUtils.validateEntityId.mockReturnValue(false);

      const result = await updateEntityField({
        entityId: 'invalid-id',
        entityType,
        fieldName,
        currentValue,
        newValue,
        entityLabel,
        t: mockT,
      });

      expect(result.success).toBe(false);
      expect(result.data).toBeUndefined();
      expect(mockPatchAPI).not.toHaveBeenCalled();
    });

    it('should return failure when entity type is undefined', async () => {
      mockedEntityValidationUtils.validateEntityId.mockReturnValue(true);

      const result = await updateEntityField({
        entityId: validEntityId,
        entityType: undefined,
        fieldName,
        currentValue,
        newValue,
        entityLabel,
        t: mockT,
      });

      expect(result.success).toBe(false);
      expect(result.data).toBeUndefined();
      expect(ToastUtils.showErrorToast).toHaveBeenCalledWith(
        'message.entity-type-required'
      );
      expect(mockPatchAPI).not.toHaveBeenCalled();
    });

    it('should return success with current value when no changes detected', async () => {
      mockedEntityValidationUtils.validateEntityId.mockReturnValue(true);

      const sameValue = [{ name: 'tag1' }];

      const result = await updateEntityField({
        entityId: validEntityId,
        entityType,
        fieldName,
        currentValue: sameValue,
        newValue: sameValue,
        entityLabel,
        t: mockT,
      });

      expect(result.success).toBe(true);
      expect(result.data).toEqual(sameValue);
      expect(mockPatchAPI).not.toHaveBeenCalled();
      expect(ToastUtils.showSuccessToast).not.toHaveBeenCalled();
    });

    it('should successfully update entity field and call onSuccess callback', async () => {
      mockedEntityValidationUtils.validateEntityId.mockReturnValue(true);
      mockPatchAPI.mockResolvedValue({ data: 'success' });

      const onSuccess = jest.fn();

      const result = await updateEntityField({
        entityId: validEntityId,
        entityType,
        fieldName,
        currentValue,
        newValue,
        entityLabel,
        onSuccess,
        t: mockT,
      });

      expect(result.success).toBe(true);
      expect(result.data).toEqual(newValue);
      expect(entityUtilClassBase.getEntityPatchAPI).toHaveBeenCalledWith(
        entityType
      );
      expect(mockPatchAPI).toHaveBeenCalledWith(
        validEntityId,
        expect.arrayContaining([
          expect.objectContaining({
            op: expect.any(String),
            path: expect.stringContaining(fieldName),
          }),
        ])
      );
      expect(ToastUtils.showSuccessToast).toHaveBeenCalledWith(
        'server.update-entity-success'
      );
      expect(onSuccess).toHaveBeenCalledWith(newValue);
    });

    it('should handle API errors and show error toast', async () => {
      mockedEntityValidationUtils.validateEntityId.mockReturnValue(true);

      const mockError = new Error('API Error') as AxiosError;
      mockPatchAPI.mockRejectedValue(mockError);

      const result = await updateEntityField({
        entityId: validEntityId,
        entityType,
        fieldName,
        currentValue,
        newValue,
        entityLabel,
        t: mockT,
      });

      expect(result.success).toBe(false);
      expect(result.data).toBeUndefined();
      expect(ToastUtils.showErrorToast).toHaveBeenCalledWith(
        mockError,
        'server.entity-updating-error'
      );
    });

    it('should not call onSuccess callback when update fails', async () => {
      mockedEntityValidationUtils.validateEntityId.mockReturnValue(true);
      mockPatchAPI.mockRejectedValue(new Error('API Error'));

      const onSuccess = jest.fn();

      await updateEntityField({
        entityId: validEntityId,
        entityType,
        fieldName,
        currentValue,
        newValue,
        entityLabel,
        onSuccess,
        t: mockT,
      });

      expect(onSuccess).not.toHaveBeenCalled();
    });

    it('should work with different field types', async () => {
      mockedEntityValidationUtils.validateEntityId.mockReturnValue(true);
      mockPatchAPI.mockResolvedValue({ data: 'success' });

      const owners = [{ id: '1', name: 'Owner1' }];
      const newOwners = [
        { id: '1', name: 'Owner1' },
        { id: '2', name: 'Owner2' },
      ];

      const result = await updateEntityField({
        entityId: validEntityId,
        entityType,
        fieldName: 'owners',
        currentValue: owners,
        newValue: newOwners,
        entityLabel: 'Owners',
        t: mockT,
      });

      expect(result.success).toBe(true);
      expect(result.data).toEqual(newOwners);
    });

    it('should handle empty arrays correctly', async () => {
      mockedEntityValidationUtils.validateEntityId.mockReturnValue(true);
      mockPatchAPI.mockResolvedValue({ data: 'success' });

      const result = await updateEntityField({
        entityId: validEntityId,
        entityType,
        fieldName,
        currentValue: [{ name: 'tag1' }],
        newValue: [],
        entityLabel,
        t: mockT,
      });

      expect(result.success).toBe(true);
      expect(result.data).toEqual([]);
      expect(mockPatchAPI).toHaveBeenCalled();
    });

    it('should generate correct JSON patch for field update', async () => {
      mockedEntityValidationUtils.validateEntityId.mockReturnValue(true);
      mockPatchAPI.mockResolvedValue({ data: 'success' });

      await updateEntityField({
        entityId: validEntityId,
        entityType,
        fieldName: 'description',
        currentValue: 'Old description',
        newValue: 'New description',
        entityLabel: 'Description',
        t: mockT,
      });

      expect(mockPatchAPI).toHaveBeenCalledWith(
        validEntityId,
        expect.arrayContaining([
          expect.objectContaining({
            path: '/description',
            value: 'New description',
          }),
        ])
      );
    });
  });

  describe('compareGuardingTags', () => {
    const label = (tagFQN: string): TagLabel =>
      ({
        tagFQN,
        source: 'Classification',
        labelType: 'Manual',
        state: 'Confirmed',
      } as TagLabel);
    const entity = (...fqns: string[]) => ({
      id: '1',
      tags: fqns.map(label),
    });
    const tryApply =
      (
        document: ReturnType<typeof entity>,
        patch: ReturnType<typeof compareGuardingTags>
      ) =>
      () =>
        applyPatch(deepClone(document), patch, true);

    it('adds no test when the tags are untouched', () => {
      const original = { ...entity('A.PII'), description: 'old' };

      expect(
        compareGuardingTags(original, { ...original, description: 'new' })
      ).toEqual([{ op: 'replace', path: '/description', value: 'new' }]);
    });

    it('needs no test to append a tag', () => {
      const patch = compareGuardingTags(
        entity('A.PII'),
        entity('A.PII', 'B.Name')
      );

      expect(patch.some(({ op }) => op === 'test')).toBe(false);
    });

    it('tests every label the patch addresses by position', () => {
      const patch = compareGuardingTags(
        entity('A.Internal', 'A.PII', 'B.Country', 'B.Email'),
        entity('A.PII', 'B.Country', 'B.Email', 'B.Name')
      );

      expect(patch.filter(({ op }) => op === 'test')).toEqual([
        { op: 'test', path: '/tags/0/tagFQN', value: 'A.Internal' },
        { op: 'test', path: '/tags/1/tagFQN', value: 'A.PII' },
        { op: 'test', path: '/tags/2/tagFQN', value: 'B.Country' },
        { op: 'test', path: '/tags/3/tagFQN', value: 'B.Email' },
      ]);
    });

    it('still applies to the copy it was built from', () => {
      const original = entity('A.Internal', 'A.PII', 'B.Country', 'B.Email');
      const updated = entity('A.PII', 'B.Country', 'B.Email', 'B.Name');

      expect(
        applyPatch(deepClone(original), compareGuardingTags(original, updated))
          .newDocument
      ).toEqual(updated);
    });

    // The silent case from #40290: another writer added A.Public after the page loaded.
    it('is refused when another writer changed the tags, instead of dropping theirs', () => {
      const original = entity('A.Internal', 'A.PII', 'B.Country', 'B.Email');
      const updated = entity('A.PII', 'B.Country', 'B.Email', 'B.Name');
      const stored = entity(
        'A.Internal',
        'A.PII',
        'A.Public',
        'B.Country',
        'B.Email'
      );

      expect(
        tryApply(stored, compareGuardingTags(original, updated))
      ).toThrow();
    });

    it('removes only the labels it saw when the whole list is removed', () => {
      const original = entity('A.PII');
      const patch = compareGuardingTags(original, { id: '1' });

      expect(
        applyPatch(deepClone(original), patch, true).newDocument.tags
      ).toEqual([]);
      expect(
        applyPatch(deepClone(entity('A.PII', 'B.Name')), patch, true)
          .newDocument.tags
      ).toEqual([label('B.Name')]);
    });

    it('still removes an empty list', () => {
      expect(compareGuardingTags({ id: '1', tags: [] }, { id: '1' })).toEqual([
        { op: 'remove', path: '/tags' },
      ]);
    });

    it('is refused when a label the whole-list removal saw has changed', () => {
      const patch = compareGuardingTags(entity('A.PII'), { id: '1' });

      expect(tryApply(entity('A.Public', 'A.PII'), patch)).toThrow();
    });

    describe('on column tags', () => {
      const table = (...fqns: string[]) => ({
        id: '1',
        columns: [{ name: 'id' }, { name: 'email', tags: fqns.map(label) }],
      });

      it('is refused when another writer changed the column tags', () => {
        const patch = compareGuardingTags(
          table('A.Internal', 'A.PII'),
          table('A.PII')
        );

        expect(
          applyPatch(deepClone(table('A.Internal', 'A.PII')), patch, true)
            .newDocument
        ).toEqual(table('A.PII'));
        expect(() =>
          applyPatch(
            deepClone(table('A.Internal', 'A.Public', 'A.PII')),
            patch,
            true
          )
        ).toThrow();
      });
    });

    describe('on nested tag lists', () => {
      const topic = (...fqns: string[]) => ({
        id: '1',
        messageSchema: {
          schemaFields: [
            {
              name: 'order',
              children: [{ name: 'email', tags: fqns.map(label) }],
            },
          ],
        },
      });
      const pipeline = (...fqns: string[]) => ({
        id: '1',
        tasks: [{ name: 'load', tags: fqns.map(label) }],
      });

      it.each([
        ['a topic schema field', topic],
        ['a pipeline task', pipeline],
      ])(
        'is refused when another writer changed the tags of %s',
        (_, build) => {
          const patch = compareGuardingTags(
            build('A.Internal', 'A.PII'),
            build('A.PII')
          );

          expect(
            applyPatch(deepClone(build('A.Internal', 'A.PII')), patch, true)
              .newDocument
          ).toEqual(build('A.PII'));
          expect(() =>
            applyPatch(
              deepClone(build('A.Internal', 'A.Public', 'A.PII')),
              patch,
              true
            )
          ).toThrow();
        }
      );
    });

    // A custom property named `tags` is not a tag list: clearing it must remove it, not empty it.
    it('leaves a custom property named `tags` alone', () => {
      const patch = compareGuardingTags(
        { id: '1', extension: { tags: ['a', 'b'], team: 'x' } },
        { id: '1', extension: { team: 'x' } }
      );

      expect(patch).toEqual([{ op: 'remove', path: '/extension/tags' }]);
    });
  });

  describe('mergeEntityStateUpdate', () => {
    interface TestEntity {
      id: string;
      name: string;
      extension?: Record<string, unknown>;
      tags?: string[];
    }

    it('should merge previous and response when no key provided', () => {
      const previous: TestEntity = {
        id: '1',
        name: 'Previous',
        tags: ['tag1'],
      };
      const response: Partial<TestEntity> = {
        name: 'Updated',
        tags: ['tag2'],
      };
      const updatedEntity: TestEntity = {
        id: '1',
        name: 'Updated',
        tags: ['tag2'],
      };

      const result = mergeEntityStateUpdate(previous, response, updatedEntity);

      expect(result).toEqual({
        id: '1',
        name: 'Updated',
        tags: ['tag2'],
      });
    });

    it('should remove field when key is provided and value is undefined', () => {
      const previous: TestEntity = {
        id: '1',
        name: 'Test',
        extension: { prop1: 'value1', prop2: 'value2' },
      };
      const response: Partial<TestEntity> = {
        id: '1',
        name: 'Test',
        extension: { prop1: 'value1' }, // API might still return partial extension
      };
      const updatedEntity: TestEntity = {
        id: '1',
        name: 'Test',
        extension: undefined, // Removing extension
      };

      const result = mergeEntityStateUpdate(
        previous,
        response,
        updatedEntity,
        'extension'
      );

      expect(result).toEqual({
        id: '1',
        name: 'Test',
      });
      expect(result.extension).toBeUndefined();
      expect('extension' in result).toBe(false);
    });

    it('should update field when key is provided and value is not undefined', () => {
      const previous: TestEntity = {
        id: '1',
        name: 'Previous',
        tags: ['tag1'],
      };
      const response: Partial<TestEntity> = {
        id: '1',
        name: 'Updated',
        tags: ['tag1', 'tag2'],
      };
      const updatedEntity: TestEntity = {
        id: '1',
        name: 'Updated',
        tags: ['tag1', 'tag2'],
      };

      const result = mergeEntityStateUpdate(
        previous,
        response,
        updatedEntity,
        'tags'
      );

      expect(result.tags).toEqual(['tag1', 'tag2']);
    });

    it('should exclude removed field from both previous and response', () => {
      const previous: TestEntity = {
        id: '1',
        name: 'Test',
        extension: { prop1: 'value1' },
        tags: ['tag1'],
      };
      const response: Partial<TestEntity> = {
        id: '1',
        name: 'Test',
        extension: { prop1: 'value1' }, // API response might still have it
        tags: ['tag1'],
      };
      const updatedEntity: TestEntity = {
        id: '1',
        name: 'Test',
        extension: undefined,
        tags: ['tag1'],
      };

      const result = mergeEntityStateUpdate(
        previous,
        response,
        updatedEntity,
        'extension'
      );

      expect(result.extension).toBeUndefined();
      expect(result.tags).toEqual(['tag1']);
    });

    it('should handle removal of non-extension fields', () => {
      const previous: TestEntity = {
        id: '1',
        name: 'Test',
        tags: ['tag1', 'tag2'],
      };
      const response: Partial<TestEntity> = {
        id: '1',
        name: 'Test',
        tags: ['tag1'],
      };
      const updatedEntity: TestEntity = {
        id: '1',
        name: 'Test',
        tags: undefined,
      };

      const result = mergeEntityStateUpdate(
        previous,
        response,
        updatedEntity,
        'tags'
      );

      expect(result.tags).toBeUndefined();
      expect('tags' in result).toBe(false);
    });

    it('should use response value when available for normal updates', () => {
      const previous: TestEntity = {
        id: '1',
        name: 'Previous',
        tags: ['tag1'],
      };
      const response: Partial<TestEntity> = {
        id: '1',
        name: 'Response Name',
        tags: ['tag2'],
      };
      const updatedEntity: TestEntity = {
        id: '1',
        name: 'Updated Name',
        tags: ['tag3'],
      };

      const result = mergeEntityStateUpdate(
        previous,
        response,
        updatedEntity,
        'name'
      );

      expect(result.name).toBe('Response Name');
    });

    it('should use updatedEntity value when not in response', () => {
      const previous: TestEntity = {
        id: '1',
        name: 'Previous',
        tags: ['tag1'],
      };
      const response: Partial<TestEntity> = {
        id: '1',
        // name not in response
      };
      const updatedEntity: TestEntity = {
        id: '1',
        name: 'Updated Name',
        tags: ['tag1'],
      };

      const result = mergeEntityStateUpdate(
        previous,
        response,
        updatedEntity,
        'name'
      );

      expect(result.name).toBe('Updated Name');
    });
  });
});
