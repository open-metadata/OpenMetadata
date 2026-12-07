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

// Mock DateTimeUtils before any imports that might use it
jest.mock('../date-time/DateTimeUtils', () => ({
  formatMonth: jest.fn((timestamp) => {
    const monthNames = [
      'Jan',
      'Feb',
      'Mar',
      'Apr',
      'May',
      'Jun',
      'Jul',
      'Aug',
      'Sep',
      'Oct',
      'Nov',
      'Dec',
    ];

    return monthNames[new Date(timestamp).getMonth()];
  }),
  customFormatDateTime: jest.fn(
    (milliseconds: number, format: string) => `${format}@${milliseconds}`
  ),
  getCurrentMillis: jest.fn(() => 1640995200000),
  getEpochMillisForPastDays: jest.fn(
    (days) => 1640995200000 - days * 24 * 60 * 60 * 1000
  ),
  getStartOfDayInMillis: jest.fn().mockImplementation((val) => val),
  getEndOfDayInMillis: jest.fn().mockImplementation((val) => val),
}));

jest.mock('js-yaml', () => ({
  dump: jest.fn((data) => JSON.stringify(data)),
}));

// Import after mocks are set up
import { DataContractProcessedResultCharts } from '../../components/DataContract/ContractExecutionChart/ContractExecutionChart.interface';
import { DataContract } from '../../generated/entity/data/dataContract';
import { DataContractResult } from '../../generated/entity/datacontract/dataContractResult';
import { ContractExecutionStatus } from '../../generated/type/contractExecutionStatus';
import {
  downloadContractYamlFile,
  formatContractExecutionDayTick,
  formatContractExecutionTick,
  generateMonthTickPositions,
  generateSelectOptionsFromString,
  getConstraintStatus,
  getContractStatusLabelBasedOnFailedResult,
  getContractStatusType,
  getDataContractStatusIcon,
  getUpdatedContractDetails,
  isInheritedContractView,
  processContractExecutionData,
} from './DataContractUtils';

describe('DataContractUtils', () => {
  describe('processContractExecutionData', () => {
    it('should process execution data with unique identifiers', () => {
      const executionData = [
        {
          id: '1',
          timestamp: 1234567890000,
          contractExecutionStatus: ContractExecutionStatus.Success,
        },
        {
          id: '2',
          timestamp: 1234567890000,
          contractExecutionStatus: ContractExecutionStatus.Failed,
        },
        {
          id: '3',
          timestamp: 1234567891000,
          contractExecutionStatus: ContractExecutionStatus.Aborted,
        },
        {
          id: '4',
          timestamp: 1234567891000,
          contractExecutionStatus: ContractExecutionStatus.Running,
        },
      ];

      const result = processContractExecutionData(
        executionData as DataContractResult[]
      );

      expect(result).toHaveLength(4);
      expect(result[0]).toEqual({
        name: '1234567890000_0',
        displayTimestamp: 1234567890000,
        value: 1,
        status: ContractExecutionStatus.Success,
        failed: 0,
        success: 1,
        aborted: 0,
        running: 0,
        data: executionData[0],
      });
      expect(result[1]).toEqual({
        name: '1234567890000_1',
        displayTimestamp: 1234567890000,
        value: 1,
        status: ContractExecutionStatus.Failed,
        failed: 1,
        success: 0,
        aborted: 0,
        running: 0,
        data: executionData[1],
      });
      expect(result[2]).toEqual({
        name: '1234567891000_2',
        displayTimestamp: 1234567891000,
        value: 1,
        status: ContractExecutionStatus.Aborted,
        failed: 0,
        success: 0,
        aborted: 1,
        running: 0,
        data: executionData[2],
      });
      expect(result[3]).toEqual({
        name: '1234567891000_3',
        displayTimestamp: 1234567891000,
        value: 1,
        status: ContractExecutionStatus.Running,
        failed: 0,
        success: 0,
        aborted: 0,
        running: 1,
        data: executionData[3],
      });
    });

    it('should handle empty execution data', () => {
      const result = processContractExecutionData([]);

      expect(result).toEqual([]);
    });
  });

  describe('generateMonthTickPositions', () => {
    it('should generate unique month tick positions', () => {
      const processedData = [
        { name: '1640995200000_0', displayTimestamp: 1640995200000 }, // Jan 2022
        { name: '1640995260000_1', displayTimestamp: 1640995260000 }, // Same month
        { name: '1643673600000_2', displayTimestamp: 1643673600000 }, // Feb 2022
        { name: '1646092800000_3', displayTimestamp: 1646092800000 }, // Mar 2022
      ];

      const result = generateMonthTickPositions(
        processedData as DataContractProcessedResultCharts[]
      );

      expect(result).toEqual([
        '1640995200000_0', // First occurrence of Jan
        '1643673600000_2', // First occurrence of Feb
        '1646092800000_3', // First occurrence of Mar
      ]);
    });

    it('should handle empty data', () => {
      const result = generateMonthTickPositions([]);

      expect(result).toEqual([]);
    });

    it('should handle data with same month', () => {
      const processedData = [
        { name: '1640995200000_0', displayTimestamp: 1640995200000 },
        { name: '1640995260000_1', displayTimestamp: 1640995260000 },
        { name: '1640995320000_2', displayTimestamp: 1640995320000 },
      ];

      const result = generateMonthTickPositions(
        processedData as DataContractProcessedResultCharts[]
      );

      expect(result).toEqual(['1640995200000_0']); // Only first occurrence
    });

    it('starts a new month across a year boundary', () => {
      const processedData = [
        {
          name: `${Date.UTC(2021, 11, 30)}_0`,
          displayTimestamp: Date.UTC(2021, 11, 30),
        },
        {
          name: `${Date.UTC(2021, 11, 31)}_1`,
          displayTimestamp: Date.UTC(2021, 11, 31),
        },
        {
          name: `${Date.UTC(2022, 0, 2)}_2`,
          displayTimestamp: Date.UTC(2022, 0, 2),
        },
      ];

      expect(
        generateMonthTickPositions(
          processedData as DataContractProcessedResultCharts[]
        )
      ).toEqual([processedData[0].name, processedData[2].name]);
    });
  });

  describe('formatContractExecutionTick', () => {
    it('should extract timestamp and format as month', () => {
      const result = formatContractExecutionTick(
        `${new Date(2022, 0, 1).getTime()}_0`
      );

      expect(result).toBe('Jan');
    });

    it('should handle different months', () => {
      expect(
        formatContractExecutionTick(`${new Date(2022, 1, 1).getTime()}_0`)
      ).toBe('Feb');
      expect(
        formatContractExecutionTick(`${new Date(2022, 2, 1).getTime()}_0`)
      ).toBe('Mar');
    });

    it('should handle invalid timestamp gracefully', () => {
      const result = formatContractExecutionTick('invalid_0');

      expect(result).toBeUndefined(); // formatMonth returns undefined for NaN
    });
  });

  describe('formatContractExecutionDayTick', () => {
    it("formats the run's timestamp as its day", () => {
      expect(formatContractExecutionDayTick('1640995200000_7')).toBe(
        'MMM d@1640995200000'
      );
    });
  });

  describe('getContractStatusLabelBasedOnFailedResult', () => {
    it('should return passed when failed count is 0', () => {
      expect(getContractStatusLabelBasedOnFailedResult(0)).toBe('label.passed');
    });

    it('should return failed when failed count is greater than 0', () => {
      expect(getContractStatusLabelBasedOnFailedResult(1)).toBe('label.failed');
      expect(getContractStatusLabelBasedOnFailedResult(10)).toBe(
        'label.failed'
      );
    });

    it('should handle undefined gracefully', () => {
      expect(getContractStatusLabelBasedOnFailedResult(undefined)).toBe(
        'label.failed'
      );
    });
  });

  describe('getConstraintStatus', () => {
    it('should return status for all validations', () => {
      const latestContractResults = {
        schemaValidation: { failed: 0 },
        semanticsValidation: { failed: 1 },
        qualityValidation: { failed: 2 },
      };

      const result = getConstraintStatus(
        latestContractResults as DataContractResult
      );

      expect(result).toEqual({
        schema: 'label.passed',
        semantic: 'label.failed',
        quality: 'label.failed',
      });
    });

    it('should handle partial validations', () => {
      const latestContractResults = {
        schemaValidation: { failed: 0 },
      };

      const result = getConstraintStatus(
        latestContractResults as DataContractResult
      );

      expect(result).toEqual({
        schema: 'label.passed',
      });
    });

    it('should return empty object when no validations', () => {
      const latestContractResults = {};

      const result = getConstraintStatus(
        latestContractResults as DataContractResult
      );

      expect(result).toEqual({});
    });

    it('should fail the SLA when any evaluated requirement was missed', () => {
      const result = getConstraintStatus({
        slaValidation: { refreshFrequencyMet: true, availabilityMet: false },
      } as DataContractResult);

      expect(result).toEqual({ sla: 'label.failed' });
    });

    it('should pass the SLA when every evaluated requirement was met', () => {
      const result = getConstraintStatus({
        slaValidation: { refreshFrequencyMet: true },
      } as DataContractResult);

      expect(result).toEqual({ sla: 'label.passed' });
    });

    it('should not pass an SLA nothing could evaluate', () => {
      const result = getConstraintStatus({
        slaValidation: { message: 'Not evaluated' },
      } as DataContractResult);

      expect(result).toEqual({ sla: 'label.not-evaluated' });
    });
  });

  describe('getContractStatusType', () => {
    it('should return correct status types', () => {
      expect(getContractStatusType('passed')).toBe('success');
      expect(getContractStatusType('success')).toBe('success');
      expect(getContractStatusType('failed')).toBe('failure');
      expect(getContractStatusType('issue')).toBe('warning');
      expect(getContractStatusType('warning')).toBe('warning');
      expect(getContractStatusType('unknown')).toBe('pending');
      expect(getContractStatusType('')).toBe('pending');
    });

    it('should be case insensitive', () => {
      expect(getContractStatusType('PASSED')).toBe('success');
      expect(getContractStatusType('Failed')).toBe('failure');
    });
  });

  describe('getUpdatedContractDetails', () => {
    it('should merge form values with contract and omit specific fields', () => {
      const contract = {
        id: '123',
        name: 'Original Name',
        description: 'Original Description',
        fullyQualifiedName: 'fqn',
        version: '1.0',
        updatedAt: 1234567890,
        updatedBy: 'user',
        testSuite: 'suite',
        deleted: false,
        changeDescription: 'change',
        latestResult: 'result',
        incrementalChangeDescription: 'incremental',
        otherField: 'value',
      };

      const formValues = {
        name: 'New Name',
        description: 'New Description',
        newField: 'newValue',
      };

      const result = getUpdatedContractDetails(
        contract as unknown as DataContract,
        formValues as unknown as DataContract
      );

      expect(result).toEqual({
        name: 'Original Name', // Name is preserved
        description: 'New Description', // Description is updated
        otherField: 'value',
        newField: 'newValue',
      });

      expect(result).not.toHaveProperty('id');
      expect(result).not.toHaveProperty('fullyQualifiedName');
      expect(result).not.toHaveProperty('version');
      expect(result).not.toHaveProperty('updatedAt');
      expect(result).not.toHaveProperty('updatedBy');
      expect(result).not.toHaveProperty('testSuite');
      expect(result).not.toHaveProperty('deleted');
      expect(result).not.toHaveProperty('changeDescription');
      expect(result).not.toHaveProperty('latestResult');
      expect(result).not.toHaveProperty('incrementalChangeDescription');
    });
  });

  describe('downloadContractYamlFile', () => {
    let createElementSpy: jest.SpyInstance;
    let appendChildSpy: jest.SpyInstance;
    let removeChildSpy: jest.SpyInstance;
    let clickSpy: jest.Mock;
    let createObjectURLSpy: jest.SpyInstance;
    let revokeObjectURLSpy: jest.SpyInstance;

    beforeEach(() => {
      clickSpy = jest.fn();
      const mockElement = {
        textContent: '',
        href: '',
        download: '',
        click: clickSpy,
      };

      createElementSpy = jest
        .spyOn(document, 'createElement')
        .mockReturnValue(mockElement as unknown as HTMLAnchorElement);
      appendChildSpy = jest
        .spyOn(document.body, 'appendChild')
        .mockImplementation(() => mockElement as unknown as Node);
      removeChildSpy = jest
        .spyOn(document.body, 'removeChild')
        .mockImplementation(() => mockElement as unknown as Node);
      // Mock URL methods on global object
      global.URL = {
        createObjectURL: jest.fn(() => 'blob:url'),
        revokeObjectURL: jest.fn(),
      } as unknown as typeof URL;
      createObjectURLSpy = global.URL.createObjectURL as jest.Mock;
      revokeObjectURLSpy = global.URL.revokeObjectURL as jest.Mock;
    });

    afterEach(() => {
      jest.restoreAllMocks();
    });

    it('should download contract as YAML file', () => {
      const contract = {
        id: '123',
        name: 'test-contract',
        description: 'Test Contract',
      };

      downloadContractYamlFile(contract as unknown as DataContract);

      expect(createElementSpy).toHaveBeenCalledWith('a');
      expect(appendChildSpy).toHaveBeenCalled();
      expect(clickSpy).toHaveBeenCalled();
      expect(removeChildSpy).toHaveBeenCalled();
      expect(createObjectURLSpy).toHaveBeenCalled();
      expect(revokeObjectURLSpy).toHaveBeenCalled();
    });
  });

  describe('getDataContractStatusIcon', () => {
    it('should return correct icon for each status', () => {
      expect(
        getDataContractStatusIcon(ContractExecutionStatus.Failed)
      ).toBeDefined();
      expect(
        getDataContractStatusIcon(ContractExecutionStatus.Aborted)
      ).toBeDefined();
      expect(
        getDataContractStatusIcon(ContractExecutionStatus.Running)
      ).toBeDefined();
      expect(
        getDataContractStatusIcon(ContractExecutionStatus.Success)
      ).toBeNull();
    });
  });

  describe('generateSelectOptionsFromString', () => {
    it('should convert string array to select options', () => {
      const input = ['hour', 'day', 'week'];
      const result = generateSelectOptionsFromString(input);

      expect(result).toEqual([
        { label: 'label.hour', value: 'hour' },
        { label: 'label.day', value: 'day' },
        { label: 'label.week', value: 'week' },
      ]);
    });

    it('should handle empty array', () => {
      const result = generateSelectOptionsFromString([]);

      expect(result).toEqual([]);
    });
  });

  describe('isInheritedContractView', () => {
    const inheritedRule = {
      name: 'Has owner',
      rule: '{}',
      inherited: true,
    } as DataContract['semantics'][number];

    it('reads the parent copy as inherited', () => {
      expect(isInheritedContractView({ inherited: true } as DataContract)).toBe(
        true
      );
    });

    it('reads an own contract that only holds results as inherited', () => {
      expect(
        isInheritedContractView({
          semantics: [inheritedRule],
          termsOfUse: { content: 'terms', inherited: true },
        } as DataContract)
      ).toBe(true);
    });

    it('reads an own contract with rules or terms of its own as the asset own', () => {
      expect(
        isInheritedContractView({
          semantics: [inheritedRule, { name: 'Own', rule: '{}' }],
        } as DataContract)
      ).toBe(false);
      expect(
        isInheritedContractView({
          semantics: [inheritedRule],
          sla: { refreshFrequency: { interval: 1, unit: 'day' } },
        } as DataContract)
      ).toBe(false);
      expect(
        isInheritedContractView({
          semantics: [inheritedRule],
          schema: [{ name: 'id' }],
        } as DataContract)
      ).toBe(false);
    });

    it('does not read a contract with nothing inherited as inherited', () => {
      expect(isInheritedContractView({} as DataContract)).toBe(false);
      expect(isInheritedContractView(undefined)).toBe(false);
    });
  });
});
