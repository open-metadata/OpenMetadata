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

import { render, screen } from '@testing-library/react';
import { ReactNode } from 'react';
import { MemoryRouter } from 'react-router-dom';
import { EntityField } from '../constants/Feeds.constants';
import { OperationPermission } from '../context/PermissionProvider/PermissionProvider.interface';
import { ProviderType } from '../generated/entity/bot';
import { Classification } from '../generated/entity/classification/classification';
import { Tag } from '../generated/entity/classification/tag';
import { ChangeDescription } from '../generated/entity/type';
import { getClassificationInfo } from './ClassificationPureUtils';
import { getTagsTableColumn } from './ClassificationUtils';
import { getEntityVersionByField } from './EntityVersionUtilsPure';
import { t } from './i18next/LocalUtil';
// Mock dependencies
jest.mock('./EntityVersionUtilsPure', () => ({
  getEntityVersionByField: jest.fn(),
}));

// setupTests stubs descriptionTableObject to [], hiding the column we assert against
jest.mock('./TableColumn.util', () => ({
  descriptionTableObject: () => [
    { key: 'description', dataIndex: 'description' },
  ],
}));

const mockGetEntityVersionByField =
  getEntityVersionByField as jest.MockedFunction<
    typeof getEntityVersionByField
  >;

describe('ClassificationUtils', () => {
  describe('getClassificationInfo', () => {
    beforeEach(() => {
      jest.clearAllMocks();
    });

    it('should return default values when no classification is provided', () => {
      const result = getClassificationInfo();

      expect(result).toEqual({
        currentVersion: '0.1',
        isClassificationDisabled: false,
        isClassificationDeleted: false,
        isTier: false,
        isSystemClassification: false,
        name: undefined,
        displayName: undefined,
        description: undefined,
      });
    });

    it('should return correct values for a regular classification', () => {
      const mockClassification: Classification = {
        id: 'test-id',
        name: 'TestClassification',
        displayName: 'Test Classification',
        description: 'Test classification description',
        version: 1.2,
        disabled: false,
        provider: ProviderType.User,
        fullyQualifiedName: 'test.classification',
        deleted: false,
        href: 'http://test.com',
        updatedAt: 1234567890,
        updatedBy: 'test-user',
      };

      const result = getClassificationInfo(mockClassification);

      expect(result).toEqual({
        currentVersion: 1.2,
        isClassificationDisabled: false,
        isClassificationDeleted: false,
        isTier: false,
        isSystemClassification: false,
        name: 'TestClassification',
        displayName: 'Test Classification',
        description: 'Test classification description',
      });
    });

    it('should identify Tier classification correctly', () => {
      const mockTierClassification: Classification = {
        id: 'tier-id',
        name: 'Tier',
        displayName: 'Tier Classification',
        description: 'Tier classification description',
        version: 1.0,
        disabled: false,
        provider: ProviderType.System,
        fullyQualifiedName: 'tier.classification',
        deleted: false,
        href: 'http://test.com',
        updatedAt: 1234567890,
        updatedBy: 'system',
      };

      const result = getClassificationInfo(mockTierClassification);

      expect(result).toEqual({
        currentVersion: 1,
        isClassificationDisabled: false,
        isClassificationDeleted: false,
        isTier: true,
        isSystemClassification: true,
        name: 'Tier',
        displayName: 'Tier Classification',
        description: 'Tier classification description',
      });
    });

    it('should identify system classification correctly', () => {
      const mockSystemClassification: Classification = {
        id: 'system-id',
        name: 'SystemClassification',
        displayName: 'System Classification',
        description: 'System classification description',
        version: 2,
        disabled: true,
        provider: ProviderType.System,
        fullyQualifiedName: 'system.classification',
        deleted: false,
        href: 'http://test.com',
        updatedAt: 1234567890,
        updatedBy: 'system',
      };

      const result = getClassificationInfo(mockSystemClassification);

      expect(result).toEqual({
        currentVersion: 2,
        isClassificationDisabled: true,
        isClassificationDeleted: false,
        isTier: false,
        isSystemClassification: true,
        name: 'SystemClassification',
        displayName: 'System Classification',
        description: 'System classification description',
      });
    });

    it('should handle disabled classification', () => {
      const mockDisabledClassification: Classification = {
        id: 'disabled-id',
        name: 'DisabledClassification',
        displayName: 'Disabled Classification',
        description: 'Disabled classification description',
        version: 1.5,
        disabled: true,
        provider: ProviderType.User,
        fullyQualifiedName: 'disabled.classification',
        deleted: false,
        href: 'http://test.com',
        updatedAt: 1234567890,
        updatedBy: 'test-user',
      };

      const result = getClassificationInfo(mockDisabledClassification);

      expect(result).toEqual({
        currentVersion: 1.5,
        isClassificationDisabled: true,
        isClassificationDeleted: false,
        isTier: false,
        isSystemClassification: false,
        name: 'DisabledClassification',
        displayName: 'Disabled Classification',
        description: 'Disabled classification description',
      });
    });

    it('should handle missing optional fields gracefully', () => {
      const mockMinimalClassification: Classification = {
        id: 'minimal-id',
        name: 'MinimalClassification',
        description: 'Minimal description',
        fullyQualifiedName: 'minimal.classification',
        deleted: false,
        href: 'http://test.com',
        updatedAt: 1234567890,
        updatedBy: 'test-user',
      };

      const result = getClassificationInfo(mockMinimalClassification);

      expect(result).toEqual({
        currentVersion: '0.1',
        isClassificationDisabled: false,
        isClassificationDeleted: false,
        isTier: false,
        isSystemClassification: false,
        name: 'MinimalClassification',
        displayName: undefined,
        description: 'Minimal description',
      });
    });

    describe('Version view functionality', () => {
      const mockChangeDescription: ChangeDescription = {
        fieldsAdded: [],
        fieldsUpdated: [],
        fieldsDeleted: [],
        previousVersion: 1.0,
      };

      const mockClassificationWithChangeDescription: Classification = {
        id: 'versioned-id',
        name: 'VersionedClassification',
        displayName: 'Versioned Classification',
        description: 'Versioned classification description',
        version: 2,
        disabled: false,
        provider: ProviderType.User,
        fullyQualifiedName: 'versioned.classification',
        deleted: false,
        href: 'http://test.com',
        updatedAt: 1234567890,
        updatedBy: 'test-user',
        changeDescription: mockChangeDescription,
      };

      beforeEach(() => {
        mockGetEntityVersionByField.mockImplementation((_, field, fallback) => {
          switch (field) {
            case EntityField.NAME:
              return 'VersionedName';
            case EntityField.DISPLAYNAME:
              return 'Versioned Display Name';
            case EntityField.DESCRIPTION:
              return 'Versioned description';
            default:
              return fallback || '';
          }
        });
      });

      it('should use EntityVersionUtils when isVersionView is true', () => {
        const result = getClassificationInfo(
          mockClassificationWithChangeDescription,
          true
        );

        expect(result).toEqual({
          currentVersion: 2,
          isClassificationDisabled: false,
          isClassificationDeleted: false,
          isTier: false,
          isSystemClassification: false,
          name: 'VersionedName',
          displayName: 'Versioned Display Name',
          description: 'Versioned description',
        });

        expect(mockGetEntityVersionByField).toHaveBeenCalledTimes(3);
        expect(mockGetEntityVersionByField).toHaveBeenCalledWith(
          mockChangeDescription,
          EntityField.NAME,
          'VersionedClassification'
        );
        expect(mockGetEntityVersionByField).toHaveBeenCalledWith(
          mockChangeDescription,
          EntityField.DISPLAYNAME,
          'Versioned Classification'
        );
        expect(mockGetEntityVersionByField).toHaveBeenCalledWith(
          mockChangeDescription,
          EntityField.DESCRIPTION,
          'Versioned classification description'
        );
      });

      it('should handle classification with no changeDescription in version view', () => {
        const classificationWithoutChangeDescription: Classification = {
          ...mockClassificationWithChangeDescription,
          changeDescription: undefined,
        };

        const result = getClassificationInfo(
          classificationWithoutChangeDescription,
          true
        );

        expect(result).toEqual({
          currentVersion: 2,
          isClassificationDisabled: false,
          isClassificationDeleted: false,
          isTier: false,
          isSystemClassification: false,
          name: 'VersionedName',
          displayName: 'Versioned Display Name',
          description: 'Versioned description',
        });

        // Should pass empty object as changeDescription
        expect(mockGetEntityVersionByField).toHaveBeenCalledWith(
          {},
          EntityField.NAME,
          'VersionedClassification'
        );
      });

      it('should not use EntityVersionUtils when isVersionView is false', () => {
        const result = getClassificationInfo(
          mockClassificationWithChangeDescription,
          false
        );

        expect(result).toEqual({
          currentVersion: 2,
          isClassificationDisabled: false,
          isClassificationDeleted: false,
          isTier: false,
          isSystemClassification: false,
          name: 'VersionedClassification',
          displayName: 'Versioned Classification',
          description: 'Versioned classification description',
        });

        expect(mockGetEntityVersionByField).not.toHaveBeenCalled();
      });
    });

    describe('Edge cases', () => {
      it('should handle undefined values correctly', () => {
        const result = getClassificationInfo(undefined);

        expect(result).toEqual({
          currentVersion: '0.1',
          isClassificationDisabled: false,
          isClassificationDeleted: false,
          isTier: false,
          isSystemClassification: false,
          name: undefined,
          displayName: undefined,
          description: undefined,
        });
      });

      it('should handle null values correctly', () => {
        // TypeScript would normally prevent this, but testing runtime behavior
        const result = getClassificationInfo(null as unknown as Classification);

        expect(result).toEqual({
          currentVersion: '0.1',
          isClassificationDisabled: false,
          isClassificationDeleted: false,
          isTier: false,
          isSystemClassification: false,
          name: undefined,
          displayName: undefined,
          description: undefined,
        });
      });

      it('should default isVersionView to false when not provided', () => {
        const mockClassification: Classification = {
          id: 'test-id',
          name: 'TestClassification',
          description: 'Test description',
          fullyQualifiedName: 'test.classification',
          deleted: false,
          href: 'http://test.com',
          updatedAt: 1234567890,
          updatedBy: 'test-user',
        };

        const result = getClassificationInfo(mockClassification);

        expect(mockGetEntityVersionByField).not.toHaveBeenCalled();
        expect(result.name).toBe('TestClassification');
      });
    });
  });
});

describe('getTagsTableColumn', () => {
  const baseArgs = {
    classificationPermissions: {} as OperationPermission,
    isClassificationDisabled: false,
    isVersionView: false,
  };

  it('should place the usage column right after the display name', () => {
    const keys = getTagsTableColumn(baseArgs).map(({ key }) => key);

    expect(keys).toEqual([
      'name',
      'displayName',
      'usageCount',
      'description',
      'actions',
    ]);
  });

  it('should omit the usage column in the version view', () => {
    const keys = getTagsTableColumn({ ...baseArgs, isVersionView: true }).map(
      ({ key }) => key
    );

    expect(keys).not.toContain('usageCount');
  });

  describe('tag name column', () => {
    // The global LocalUtil mock drops options, which would hide the
    // interpolated label; render them so the assertion pins both keys.
    beforeEach(() => {
      jest
        .mocked(t)
        .mockImplementation((key, options) =>
          options ? `${key} - ${JSON.stringify(options)}` : key
        );
    });

    afterEach(() => {
      jest.mocked(t).mockImplementation((key) => key);
    });

    const renderNameCell = (tag: Tag) => {
      const nameColumn = getTagsTableColumn(baseArgs).find(
        ({ key }) => key === 'name'
      );

      render(
        <MemoryRouter>
          {nameColumn?.render?.(tag.name, tag, 0) as ReactNode}
        </MemoryRouter>
      );
    };

    it('should link a child tag to its parent tag', () => {
      renderNameCell({
        id: 'email-id',
        name: 'Email',
        description: '',
        fullyQualifiedName: 'PII.Sensitive.Email',
        parent: {
          id: 'sensitive-id',
          type: 'tag',
          name: 'Sensitive',
          displayName: 'Sensitive Data',
          fullyQualifiedName: 'PII.Sensitive',
        },
      });

      expect(screen.getByTestId('Email-parent')).toHaveTextContent(
        'label.-with-colon - {"text":"label.parent"} Sensitive'
      );
      expect(screen.getByRole('link', { name: 'Sensitive' })).toHaveAttribute(
        'href',
        '/tag/PII.Sensitive'
      );
      expect(screen.getByTestId('Email-parent-link')).toHaveAttribute(
        'href',
        '/tag/PII.Sensitive'
      );
    });

    it('should not show a parent for a top-level tag', () => {
      renderNameCell({
        id: 'sensitive-id',
        name: 'Sensitive',
        description: '',
        fullyQualifiedName: 'PII.Sensitive',
      });

      expect(screen.getByTestId('Sensitive')).toBeInTheDocument();
      expect(screen.queryByTestId('Sensitive-parent')).not.toBeInTheDocument();
    });
  });
});
