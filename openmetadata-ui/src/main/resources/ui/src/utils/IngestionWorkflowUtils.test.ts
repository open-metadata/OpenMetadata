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
  createErrorHandler,
  toErrorList,
  unwrapErrorHandler,
} from '@rjsf/utils';
import { customizeValidator } from '@rjsf/validator-ajv8';
import { createElement } from 'react';
import { ServiceCategory } from '../enums/service.enum';
import {
  Pipeline,
  PipelineType as WorkflowType,
} from '../generated/api/services/ingestionPipelines/createIngestionPipeline';
import profilerConfigurationClassBase from '../pages/ProfilerConfigurationPage/ProfilerConfigurationClassBase';

import {
  cleanWorkFlowData,
  getHiddenSystemMetricsFields,
  getMetadataSchemaByServiceCategory,
  getSchemaByWorkflowType,
  isAnyClassificationLanguage,
  validateIngestionWorkflowData,
  validateOwnerConfigMaps,
  validateSpacyModel,
} from './IngestionWorkflowUtils';

const MOCK_WORKFLOW_DATA = {
  type: 'DashboardMetadata',
  dashboardFilterPattern: {
    includes: [],
    excludes: [],
  },
  chartFilterPattern: {
    includes: [],
    excludes: [],
  },
  dataModelFilterPattern: {
    includes: [],
    excludes: [],
  },
  projectFilterPattern: {
    includes: [],
    excludes: [],
  },
  lineageInformation: {
    dbServiceNames: [],
  },
  includeOwners: false,
  markDeletedDashboards: true,
  markDeletedDataModels: true,
  includeTags: true,
  includeDataModels: true,
} as Pipeline;

const MOCK_CLEANED_WORKFLOW_DATA = {
  lineageInformation: {
    dbServiceNames: [],
  },
  includeDataModels: true,
  includeOwners: false,
  includeTags: true,
  markDeletedDashboards: true,
  markDeletedDataModels: true,
  type: 'DashboardMetadata',
};

const validator = customizeValidator();

describe('Ingestion Workflow tests', () => {
  describe('connector-specific profiler fields', () => {
    beforeEach(() => {
      jest
        .spyOn(profilerConfigurationClassBase, 'getSparkAgentField')
        .mockImplementation((serviceType) =>
          serviceType === 'supported' ? () => createElement('div') : undefined
        );
    });

    afterEach(() => {
      jest.restoreAllMocks();
    });

    it('allows downstream connectors to opt into system metrics lookback', () => {
      jest
        .spyOn(profilerConfigurationClassBase, 'getSystemMetricsServices')
        .mockReturnValue(new Set(['custom']));

      expect(
        getHiddenSystemMetricsFields(WorkflowType.Profiler, 'custom')
      ).toEqual(['systemMetricsJobProjectIds']);
    });

    it.each(['unsupported', undefined])(
      'keeps Native profiling valid without a hidden engine requirement for %s',
      (serviceType) => {
        const schema = getSchemaByWorkflowType(
          WorkflowType.Profiler,
          ServiceCategory.DATABASE_SERVICES,
          serviceType
        );

        expect(schema.properties).not.toHaveProperty('rootProcessingEngine');
        expect(
          validator.validateFormData(
            { name: 'my_profiler', processingEngine: { type: 'Native' } },
            schema
          ).errors
        ).toEqual([]);
      }
    );

    it('accepts a saved supported Spark selection and rejects an incomplete one', () => {
      const schema = getSchemaByWorkflowType(
        WorkflowType.Profiler,
        ServiceCategory.DATABASE_SERVICES,
        'supported'
      );

      expect(schema.properties).toHaveProperty('rootProcessingEngine');
      expect(
        validator.validateFormData(
          {
            name: 'my_profiler',
            rootProcessingEngine: { type: 'ingestionRunner', id: 'engine-1' },
          },
          schema
        ).errors
      ).toEqual([]);
      expect(
        validator.validateFormData(
          {
            name: 'my_profiler',
            rootProcessingEngine: { type: 'ingestionRunner' },
          },
          schema
        ).errors
      ).toEqual(
        expect.arrayContaining([
          expect.objectContaining({
            name: 'required',
            property: '.rootProcessingEngine.id',
          }),
        ])
      );
    });

    it('does not add a processing-engine selector to other workflow types', () => {
      expect(
        getSchemaByWorkflowType(
          WorkflowType.Metadata,
          ServiceCategory.DATABASE_SERVICES,
          'supported'
        ).properties
      ).not.toHaveProperty('rootProcessingEngine');
    });
  });

  it('should getMetadataSchemaByServiceCategory return the correct schema for each service category', () => {
    const databaseSchema = getMetadataSchemaByServiceCategory(
      ServiceCategory.DATABASE_SERVICES
    );
    const metadataSchema = getMetadataSchemaByServiceCategory(
      ServiceCategory.METADATA_SERVICES
    );
    const dashboardSchema = getMetadataSchemaByServiceCategory(
      ServiceCategory.DASHBOARD_SERVICES
    );
    const messagingSchema = getMetadataSchemaByServiceCategory(
      ServiceCategory.MESSAGING_SERVICES
    );

    expect(databaseSchema).toBeDefined();
    expect(metadataSchema).toBeDefined();
    expect(dashboardSchema).toBeDefined();
    expect(messagingSchema).toBeDefined();
  });

  it('should getMetadataSchemaByServiceCategory return an empty object for an unknown service category', () => {
    const unknownSchema = getMetadataSchemaByServiceCategory(
      'unknown-category' as ServiceCategory
    );

    expect(unknownSchema).toEqual({});
  });

  it('should getSchemaByWorkflowType return the correct schema for each workflow type', () => {
    const metadataSchema = getSchemaByWorkflowType(
      WorkflowType.Metadata,
      ServiceCategory.PIPELINE_SERVICES
    );
    const profilerSchema = getSchemaByWorkflowType(
      WorkflowType.Profiler,
      ServiceCategory.PIPELINE_SERVICES
    );
    const usageSchema = getSchemaByWorkflowType(
      WorkflowType.Usage,
      ServiceCategory.PIPELINE_SERVICES
    );
    const autoClassificationSchema = getSchemaByWorkflowType(
      WorkflowType.AutoClassification,
      ServiceCategory.DATABASE_SERVICES
    );

    expect(metadataSchema).toBeDefined();
    expect(profilerSchema).toBeDefined();
    expect(usageSchema).toBeDefined();
    expect(autoClassificationSchema).toBeDefined();
  });

  it('should getSchemaByWorkflowType return a default object with for an unknown workflow type', () => {
    const unknownSchema = getSchemaByWorkflowType(
      'unknown-type' as WorkflowType,
      ServiceCategory.PIPELINE_SERVICES
    );

    expect(unknownSchema).toHaveProperty('properties.displayName');
  });

  it('should getSchemaByWorkflowType include display Name for each schema', () => {
    const metadataSchema = getSchemaByWorkflowType(
      WorkflowType.Metadata,
      ServiceCategory.PIPELINE_SERVICES
    );

    expect(metadataSchema).toBeDefined();
    expect(metadataSchema).toHaveProperty('properties.displayName');
  });

  it('cleanWorkFlowData should remove the filter patterns if the includes and excludes are empty', () => {
    const cleanedData = cleanWorkFlowData(MOCK_WORKFLOW_DATA);

    expect(cleanedData).toStrictEqual(MOCK_CLEANED_WORKFLOW_DATA);
  });
});

describe('validateOwnerConfigMaps', () => {
  const validate = (formData: Record<string, unknown>) =>
    toErrorList(
      unwrapErrorHandler(
        validateOwnerConfigMaps(formData, createErrorHandler(formData))
      )
    );

  it('flags a named ownerConfig map row left without an owner', () => {
    const errors = validate({
      ownerConfig: {
        database: { sales_db: {} },
        databaseSchema: { public: [] },
        table: { orders: 'order-team' },
      },
    });

    expect(errors.map(({ property }) => property)).toEqual([
      '.ownerConfig.database',
      '.ownerConfig.database.sales_db',
      '.ownerConfig.databaseSchema',
      '.ownerConfig.databaseSchema.public',
    ]);
    expect(
      errors.every(
        ({ message }) => message === 'message.field-text-is-required'
      )
    ).toBe(true);
  });

  it('leaves untouched newKey rows to the submit cleanup', () => {
    expect(
      validate({ ownerConfig: { database: { newKey: {}, 'newKey-1': [] } } })
    ).toEqual([]);
  });

  it('accepts filled rows and the single-owner string form', () => {
    expect(
      validate({
        ownerConfig: {
          database: 'database-admins',
          table: { orders: ['alice', 'bob'] },
        },
      })
    ).toEqual([]);
  });

  it('ignores forms without ownerConfig', () => {
    expect(validate({ type: 'DashboardMetadata' })).toEqual([]);
  });
});

describe('spacyModel workflow data helpers', () => {
  const validate = (formData: Record<string, unknown>) =>
    toErrorList(
      unwrapErrorHandler(
        validateSpacyModel(formData as Pipeline, createErrorHandler(formData))
      )
    );

  it('isAnyClassificationLanguage recognizes any case-insensitively with whitespace', () => {
    expect(isAnyClassificationLanguage('any')).toBe(true);
    expect(isAnyClassificationLanguage(' ANY ')).toBe(true);
    expect(isAnyClassificationLanguage('en')).toBe(false);
    expect(isAnyClassificationLanguage('fr')).toBe(false);
    expect(isAnyClassificationLanguage('')).toBe(false);
    expect(isAnyClassificationLanguage(undefined)).toBe(false);
  });

  it('cleanWorkFlowData trims spacyModel, drops blank values, and strips overrides under any', () => {
    expect(
      cleanWorkFlowData({
        type: 'AutoClassification',
        classificationLanguage: 'fr',
        spacyModel: '  en_core_web_trf  ',
      } as Pipeline)
    ).toStrictEqual({
      type: 'AutoClassification',
      classificationLanguage: 'fr',
      spacyModel: 'en_core_web_trf',
    });

    expect(
      cleanWorkFlowData({
        type: 'AutoClassification',
        spacyModel: '   ',
      } as Pipeline)
    ).toStrictEqual({
      type: 'AutoClassification',
    });

    expect(
      cleanWorkFlowData({
        type: 'AutoClassification',
        classificationLanguage: 'any',
        spacyModel: 'en_core_web_trf',
      } as Pipeline)
    ).toStrictEqual({
      type: 'AutoClassification',
      classificationLanguage: 'any',
    });
  });

  it('validateSpacyModel ignores spacyModel under any and validates specific or defaulted languages', () => {
    expect(
      validate({
        type: 'AutoClassification',
        classificationLanguage: 'any',
        spacyModel: '../evil',
      })
    ).toEqual([]);
    expect(validate({ type: 'AutoClassification' })).toEqual([]);
    expect(
      validate({ type: 'AutoClassification', spacyModel: 'en_core_web_trf' })
    ).toEqual([]);
    expect(
      validate({ type: 'AutoClassification', spacyModel: 'a'.repeat(128) })
    ).toEqual([]);

    for (const value of [
      '  en_core_web_trf  ',
      ` ${'a'.repeat(128)} `,
      '   ',
      '',
    ]) {
      expect(
        validate({ type: 'AutoClassification', spacyModel: value })
      ).toEqual([]);
    }

    for (const invalid of [
      '../evil',
      '/opt/model',
      'blank:en',
      '  a b  ',
      ` ${'a'.repeat(129)} `,
    ]) {
      const errors = validate({
        type: 'AutoClassification',
        spacyModel: invalid,
      });

      expect(errors).toEqual([
        expect.objectContaining({
          property: '.spacyModel',
          message: 'message.field-text-is-invalid',
        }),
      ]);
    }
  });

  it('validateIngestionWorkflowData runs both ownerConfig and spacyModel checks', () => {
    const formData: Record<string, unknown> = {
      type: 'AutoClassification',
      spacyModel: '../evil',
      ownerConfig: { table: { orders: {} } },
    };
    const errors = toErrorList(
      unwrapErrorHandler(
        validateIngestionWorkflowData(formData, createErrorHandler(formData))
      )
    );

    expect(errors).toEqual(
      expect.arrayContaining([
        expect.objectContaining({
          property: '.spacyModel',
          message: 'message.field-text-is-invalid',
        }),
        expect.objectContaining({
          property: '.ownerConfig.table.orders',
          message: 'message.field-text-is-required',
        }),
      ])
    );
  });
});
