/*
 *  Copyright 2024 Collate.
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
import { Task } from '../../generated/entity/tasks/task';
import { TestCaseStatus } from '../../generated/tests/testCase';
import {
  applyStatusPlacements,
  formatTestSummaryYAxis,
  getParameterBounds,
  getStatusChartStatus,
  getTestSummaryTooltipPosition,
  getThresholdReference,
  isSameTooltipPosition,
  isTestSummaryTooltipBoundary,
  placedSeriesKey,
  PLACED_KEYS_FIELD,
  prepareChartData,
  PrepareChartDataType,
} from './TestSummaryGraphUtils';

jest.mock('../../constants/profiler.constant', () => {
  return {
    COLORS: ['#7147E8', '#B02AAC', '#B02AAC', '#1890FF', '#008376'],
  };
});

jest.mock('../../utils/DataInsightUtils', () => {
  return {
    getRandomHexColor: jest.fn().mockReturnValue('#7147E8'),
  };
});

jest.mock('../ChartUtils', () => ({
  axisTickFormatter: jest.fn((value: number) => {
    if (value >= 1_000_000) {
      return `${value / 1_000_000}M`;
    }

    if (value >= 1_000) {
      return `${value / 1_000}k`;
    }

    return String(value);
  }),
}));

describe('prepareChartData', () => {
  it('should resolve incident metadata from tasks', () => {
    const incidentId = '3093dbee-196b-4284-9f97-7103063d0dd7';
    const task = {
      id: incidentId,
      taskId: 'TASK-00244',
    } as Task;

    const result = prepareChartData({
      tasks: [task],
      testCaseParameterValue: [],
      testCaseResults: [
        {
          incidentId,
          testCaseStatus: TestCaseStatus.Failed,
          timestamp: 1720525804736,
        },
      ],
    });

    expect(result.data[0].task).toEqual(task);
  });

  it('should not attach an incident to results that have no incidentId', () => {
    const result = prepareChartData({
      tasks: [{ id: 'd0a1c3e2-6b64-4f2e-9a1a-3d0a5f8b7c22' } as Task],
      testCaseParameterValue: [],
      testCaseResults: [
        {
          testCaseStatus: TestCaseStatus.Success,
          timestamp: 1720525804736,
        },
      ],
    });

    expect(result.data[0].task).toBeUndefined();
  });

  it('should prepare chart data correctly', () => {
    const testObj = {
      testCaseParameterValue: [
        {
          name: 'minValueForMaxInCol',
          value: '1720165283528',
        },
        {
          name: 'maxValueForMaxInCol',
          value: '1720275283528',
        },
      ],
      testCaseResults: [
        {
          timestamp: 1720525804736,
          testCaseStatus: 'Failed',
          result:
            'Found max=1720520076998 vs.  the expected min=1720165283528.0, max=1720275283528.0.',
          testResultValue: [
            {
              name: 'max',
              value: '1720520076998',
            },
          ],
          incidentId: '3093dbee-196b-4284-9f97-7103063d0dd7',
          maxBound: 1720275283528,
          minBound: 1720165283528,
        },
        {
          timestamp: 1720525503943,
          testCaseStatus: 'Failed',
          result:
            'Found max=1720520076998 vs.  the expected min=1720165283528.0, max=1720275283528.0.',
          testResultValue: [
            {
              name: 'max',
              value: '1720520076998',
            },
          ],
          incidentId: '3093dbee-196b-4284-9f97-7103063d0dd7',
          maxBound: 1720275283528,
          minBound: 1720165283528,
        },
      ],
      tasks: [],
    } as PrepareChartDataType;

    const result = prepareChartData(testObj);

    expect(result).toEqual({
      data: [
        {
          boundArea: [1720165283528, 1720275283528],
          incidentId: '3093dbee-196b-4284-9f97-7103063d0dd7',
          max: 1720520076998,
          name: 1720525503943,
          status: 'Failed',
          task: undefined,
        },
        {
          boundArea: [1720165283528, 1720275283528],
          incidentId: '3093dbee-196b-4284-9f97-7103063d0dd7',
          max: 1720520076998,
          name: 1720525804736,
          status: 'Failed',
          task: undefined,
        },
      ],
      information: [
        {
          color: '#7147E8',
          label: 'max',
        },
      ],
      showAILearningBanner: false,
    });
  });

  it('should handle min/max bound correctly', () => {
    const testObj = {
      testCaseParameterValue: [],
      testCaseResults: [
        {
          timestamp: 1720525804736,
          testCaseStatus: 'Failed',
          result:
            'Found max=1720520076998 vs.  the expected min=1720165283528.0, max=1720275283528.0.',
          testResultValue: [
            {
              name: 'max',
              value: '1720520076998',
            },
          ],
          incidentId: '3093dbee-196b-4284-9f97-7103063d0dd7',
          maxBound: 1720275283528,
        },
        {
          timestamp: 1720525503943,
          testCaseStatus: 'Failed',
          result:
            'Found max=1720520076998 vs.  the expected min=1720165283528.0, max=1720275283528.0.',
          testResultValue: [
            {
              name: 'max',
              value: '1720520076998',
            },
          ],
          incidentId: '3093dbee-196b-4284-9f97-7103063d0dd7',
          minBound: 1720165283528,
        },
        {
          timestamp: 1720525503943,
          testCaseStatus: 'Failed',
          result:
            'Found max=1720520076998 vs.  the expected min=1720165283528.0, max=1720275283528.0.',
          testResultValue: [
            {
              name: 'max',
              value: '1720520076998',
            },
          ],
          incidentId: '3093dbee-196b-4284-9f97-7103063d0dd7',
          maxBound: 1720275283528,
          minBound: 1720165283528,
        },
      ],
      tasks: [],
    } as PrepareChartDataType;

    const result = prepareChartData(testObj);

    expect(result).toEqual({
      data: [
        {
          boundArea: [1720165283528, 1720275283528],
          incidentId: '3093dbee-196b-4284-9f97-7103063d0dd7',
          max: 1720520076998,
          name: 1720525503943,
          status: 'Failed',
          task: undefined,
        },
        {
          boundArea: undefined,
          incidentId: '3093dbee-196b-4284-9f97-7103063d0dd7',
          max: 1720520076998,
          name: 1720525503943,
          status: 'Failed',
          task: undefined,
        },
        {
          boundArea: undefined,
          incidentId: '3093dbee-196b-4284-9f97-7103063d0dd7',
          max: 1720520076998,
          name: 1720525804736,
          status: 'Failed',
          task: undefined,
        },
      ],
      information: [
        {
          color: '#7147E8',
          label: 'max',
        },
      ],
      showAILearningBanner: true,
    });
  });

  it('should handle empty testCaseParameterValue correctly', () => {
    const testObj = {
      testCaseParameterValue: [],
      testCaseResults: [
        {
          timestamp: 1720525804736,
          testCaseStatus: 'Failed',
          result:
            'Found max=1720520076998 vs.  the expected min=1720165283528.0, max=1720275283528.0.',
          testResultValue: [
            {
              name: 'max',
              value: '1720520076998',
            },
          ],
          incidentId: '3093dbee-196b-4284-9f97-7103063d0dd7',
          maxBound: 1720275283528,
          minBound: 1720165283528,
        },
      ],
      tasks: [],
    } as PrepareChartDataType;

    const result = prepareChartData(testObj);

    expect(result).toEqual({
      data: [
        {
          boundArea: [1720165283528, 1720275283528],
          incidentId: '3093dbee-196b-4284-9f97-7103063d0dd7',
          max: 1720520076998,
          name: 1720525804736,
          status: 'Failed',
          task: undefined,
        },
      ],
      information: [
        {
          color: '#7147E8',
          label: 'max',
        },
      ],
      showAILearningBanner: false,
    });
  });

  it('should handle empty testCaseResults correctly', () => {
    const testObj = {
      testCaseParameterValue: [
        {
          name: 'minValueForMaxInCol',
          value: '1720165283528',
        },
        {
          name: 'maxValueForMaxInCol',
          value: '1720275283528',
        },
      ],
      testCaseResults: [],
      tasks: [],
    } as PrepareChartDataType;

    const result = prepareChartData(testObj);

    expect(result).toEqual({
      data: [],
      information: [],
      showAILearningBanner: false,
    });
  });

  it('should handle string value in testCaseParams correctly', () => {
    const testObj = {
      testCaseParameterValue: [
        {
          name: 'minValueForMaxInCol',
          value: 'Sales',
        },
        {
          name: 'maxValueForMaxInCol',
          value: '1720275283528',
        },
      ],
      testCaseResults: [
        {
          timestamp: 1720525804736,
          testCaseStatus: 'Failed',
          result:
            'Found max=1720520076998 vs.  the expected min=1720165283528.0, max=1720275283528.0.',
          testResultValue: [
            {
              name: 'max',
              value: '1720520076998',
            },
          ],
          incidentId: '3093dbee-196b-4284-9f97-7103063d0dd7',
        },
      ],
      tasks: [],
    } as PrepareChartDataType;

    const result = prepareChartData(testObj);

    expect(result).toEqual({
      data: [
        {
          boundArea: undefined,
          incidentId: '3093dbee-196b-4284-9f97-7103063d0dd7',
          max: 1720520076998,
          name: 1720525804736,
          status: 'Failed',
          task: undefined,
        },
      ],
      information: [
        {
          color: '#7147E8',
          label: 'max',
        },
      ],
      showAILearningBanner: true,
    });
  });

  // The band is the allowed range, so it is read by parameter name, not by
  // position, and keeps decimal bounds.
  it.each<
    [
      string,
      PrepareChartDataType['testCaseParameterValue'],
      [number, number] | undefined
    ]
  >([
    [
      'decimal bounds',
      [
        { name: 'minValueForMeanInCol', value: '0.5' },
        { name: 'maxValueForMeanInCol', value: '1.5' },
      ],
      [0.5, 1.5],
    ],
    [
      'a range that also has a threshold',
      [
        { name: 'minValue', value: '12' },
        { name: 'maxValue', value: '34' },
        { name: 'threshold', value: '5' },
      ],
      [12, 34],
    ],
    [
      'an expected value and a threshold, which state no range',
      [
        { name: 'value', value: '10000' },
        { name: 'threshold', value: '5' },
      ],
      undefined,
    ],
  ])(
    'should read the allowed band from %s',
    (_, testCaseParameterValue, boundArea) => {
      const { data } = prepareChartData({
        testCaseParameterValue,
        testCaseResults: [
          {
            timestamp: 1720525804736,
            testCaseStatus: TestCaseStatus.Success,
            testResultValue: [{ name: 'value', value: '1' }],
          },
        ],
      });

      expect(data[0].boundArea).toEqual(boundArea);
    }
  );

  it('should show calculate test case result params accurately', () => {
    const testObj = {
      testCaseParameterValue: [],
      testCaseResults: [
        {
          timestamp: 1720525804736,
          testCaseStatus: 'Aborted',
          result:
            'Found max=1720520076998 vs.  the expected min=1720165283528.0, max=1720275283528.0.',
          testResultValue: [],
          incidentId: '3093dbee-196b-4284-9f97-7103063d0dd7',
        },
        {
          timestamp: 1720525503943,
          testCaseStatus: 'Failed',
          result:
            'Found max=1720520076998 vs.  the expected min=1720165283528.0, max=1720275283528.0.',
          testResultValue: [
            {
              name: 'max',
              value: '1720520076998',
            },
          ],
          incidentId: '3093dbee-196b-4284-9f97-7103063d0dd7',
          minBound: 1720165283528,
        },
      ],
      tasks: [],
    } as PrepareChartDataType;

    const result = prepareChartData(testObj);

    expect(result).toEqual({
      data: [
        {
          boundArea: undefined,
          incidentId: '3093dbee-196b-4284-9f97-7103063d0dd7',
          max: 1720520076998,
          name: 1720525503943,
          status: 'Failed',
          task: undefined,
        },
        {
          boundArea: undefined,
          incidentId: '3093dbee-196b-4284-9f97-7103063d0dd7',
          name: 1720525804736,
          status: 'Aborted',
          task: undefined,
        },
      ],
      information: [
        {
          color: '#7147E8',
          label: 'max',
        },
      ],
      showAILearningBanner: true,
    });
  });

  it('should not calculate params for aborted test', () => {
    const testObj = {
      testCaseParameterValue: [],
      testCaseResults: [
        {
          timestamp: 1720525804736,
          testCaseStatus: 'Aborted',
          result:
            'Found max=1720520076998 vs.  the expected min=1720165283528.0, max=1720275283528.0.',
          testResultValue: [],
          incidentId: '3093dbee-196b-4284-9f97-7103063d0dd7',
        },
        {
          timestamp: 1720525503943,
          testCaseStatus: 'Aborted',
          result:
            'Found max=1720520076998 vs.  the expected min=1720165283528.0, max=1720275283528.0.',
          testResultValue: [],
          incidentId: '3093dbee-196b-4284-9f97-7103063d0dd7',
        },
      ],
      tasks: [],
    } as PrepareChartDataType;

    const result = prepareChartData(testObj);

    expect(result).toEqual({
      data: [
        {
          boundArea: undefined,
          incidentId: '3093dbee-196b-4284-9f97-7103063d0dd7',
          name: 1720525503943,
          status: 'Aborted',
          task: undefined,
        },
        {
          boundArea: undefined,
          incidentId: '3093dbee-196b-4284-9f97-7103063d0dd7',
          name: 1720525804736,
          status: 'Aborted',
          task: undefined,
        },
      ],
      // No run measured anything, so one series stands in for their points.
      information: [{ label: 'value', color: '#7147E8' }],
      showAILearningBanner: true,
    });
  });

  it('should leave out the Table Diff values that are not numbers', () => {
    const result = prepareChartData({
      testCaseParameterValue: [],
      testCaseResults: [
        {
          timestamp: 1720525804736,
          testCaseStatus: 'Failed',
          testResultValue: [
            { name: 'diffCount', value: '52' },
            { name: 'columnDiffCounts', value: '{"city": 49, "name": 3}' },
          ],
        },
      ],
      tasks: [],
    } as PrepareChartDataType);

    expect(result.information.map(({ label }) => label)).toEqual(['diffCount']);
    expect(result.data[0]).not.toHaveProperty('columnDiffCounts');
  });

  it('should name no series when there are no runs', () => {
    expect(
      prepareChartData({
        testCaseParameterValue: [],
        testCaseResults: [],
        tasks: [],
      } as PrepareChartDataType).information
    ).toEqual([]);
  });
});

describe('getStatusChartStatus', () => {
  it.each([
    [TestCaseStatus.Success, 'success'],
    [TestCaseStatus.Failed, 'failed'],
    [TestCaseStatus.Queued, 'info'],
    [TestCaseStatus.Aborted, 'warning'],
    [undefined, 'warning'],
  ])('should map %s to the %s chart status', (status, expected) => {
    expect(getStatusChartStatus(status)).toBe(expected);
  });
});

describe('isTestSummaryTooltipBoundary', () => {
  it('should accept a box with every coordinate finite', () => {
    expect(
      isTestSummaryTooltipBoundary({ x: 0, y: 0, width: 10, height: 5 })
    ).toBe(true);
  });

  it('should reject a box with a missing or non-finite coordinate', () => {
    expect(isTestSummaryTooltipBoundary({ x: 0, y: 0, width: 10 })).toBe(false);
    expect(
      isTestSummaryTooltipBoundary({
        x: 0,
        y: 0,
        width: 10,
        height: Number.NaN,
      })
    ).toBe(false);
  });
});

describe('formatTestSummaryYAxis', () => {
  it('should use freshness format when useFreshnessFormat is true', () => {
    expect(formatTestSummaryYAxis(0, true)).toBe('0s');
    expect(formatTestSummaryYAxis(90, true)).toBe('1m 30s');
    expect(formatTestSummaryYAxis(3600, true)).toBe('1h');
  });

  it('should use axis tick format when useFreshnessFormat is false', () => {
    expect(formatTestSummaryYAxis(1000, false)).toBe('1k');
    expect(formatTestSummaryYAxis(1_000_000, false)).toBe('1M');
  });
});

describe('getTestSummaryTooltipPosition', () => {
  const boundary = { height: 300, width: 800, x: 80, y: 16 };
  const tooltipSize = { height: 160, width: 240 };

  it('should keep the preferred bottom-right placement when it fits', () => {
    expect(
      getTestSummaryTooltipPosition({
        anchor: { x: 200, y: 80 },
        boundary,
        gap: 4,
        tooltipSize,
      })
    ).toEqual({ x: 204, y: 84 });
  });

  it('should flip above when the tooltip would overflow the bottom', () => {
    expect(
      getTestSummaryTooltipPosition({
        anchor: { x: 200, y: 280 },
        boundary,
        gap: 4,
        tooltipSize,
      })
    ).toEqual({ x: 204, y: 116 });
  });

  it('should flip left when the tooltip would overflow the right edge', () => {
    expect(
      getTestSummaryTooltipPosition({
        anchor: { x: 850, y: 80 },
        boundary,
        gap: 4,
        tooltipSize,
      })
    ).toEqual({ x: 606, y: 84 });
  });

  it('should flip both axes at the bottom-right corner', () => {
    expect(
      getTestSummaryTooltipPosition({
        anchor: { x: 850, y: 280 },
        boundary,
        gap: 4,
        tooltipSize,
      })
    ).toEqual({ x: 606, y: 116 });
  });

  it('should clamp oversized tooltips to the boundary origin', () => {
    expect(
      getTestSummaryTooltipPosition({
        anchor: { x: 400, y: 150 },
        boundary,
        gap: 4,
        tooltipSize: { height: 400, width: 900 },
      })
    ).toEqual({ x: 80, y: 16 });
  });
});

describe('isSameTooltipPosition', () => {
  it('should treat sub-pixel measurement noise as the same position', () => {
    expect(
      isSameTooltipPosition({ x: 516, y: 196 }, { x: 516.25, y: 195.75 })
    ).toBe(true);
  });

  it('should treat a visible shift as a new position', () => {
    expect(isSameTooltipPosition({ x: 516, y: 196 }, { x: 520, y: 196 })).toBe(
      false
    );
    expect(isSameTooltipPosition({ x: 516, y: 196 }, { x: 516, y: 204 })).toBe(
      false
    );
  });

  it('should treat an identical position as the same position', () => {
    expect(isSameTooltipPosition({ x: 516, y: 196 }, { x: 516, y: 196 })).toBe(
      true
    );
  });
});

describe('getThresholdReference', () => {
  const params = (values: Record<string, string>) =>
    Object.entries(values).map(([name, value]) => ({ name, value }));

  it('should not read minRowsPerDimension as a lower bound', () => {
    const notNullRollUp = params({
      threshold: '10',
      thresholdUnit: 'PERCENTAGE',
      dimensionFailurePolicy: 'ANY_DIMENSION',
      minRowsPerDimension: '4',
    });

    expect(getParameterBounds(notNullRollUp).min).toBeUndefined();
    expect(getThresholdReference(notNullRollUp)?.labelKey).not.toBe(
      'label.allowed-min'
    );
  });

  it('should read the single assertion parameter as the expected value', () => {
    expect(
      getThresholdReference(
        params({ value: '10000', threshold: '5', thresholdUnit: 'PERCENTAGE' })
      )
    ).toEqual({
      y: 10000,
      labelKey: 'label.expected-value',
      labelValue: (10000).toLocaleString(),
    });
  });

  // `threshold` is a tolerance on tableRowCountToEqual and the assertion
  // itself on tableCustomSQLQuery, so it only becomes the line when no other
  // numeric parameter carries the assertion.
  it('should fall back to threshold when it is the only numeric parameter', () => {
    expect(
      getThresholdReference(
        params({
          sqlExpression: 'SELECT 1',
          strategy: 'ROWS',
          operator: '==',
          threshold: '0',
        })
      )
    ).toEqual({
      y: 0,
      labelKey: 'label.threshold-value',
      labelValue: (0).toLocaleString(),
    });
  });

  it('should draw the upper bound for a two-sided range', () => {
    expect(
      getThresholdReference(params({ minValue: '1', maxValue: '3489' }))
    ).toEqual({ y: 3489, labelKey: 'label.allowed-max' });
  });

  // tableRowInsertedCountToBeBetween requires rangeInterval, a time window,
  // while its bounds are optional.
  it('should read a lone min as the allowed min, not the range interval', () => {
    expect(
      getThresholdReference(params({ min: '50', rangeInterval: '1000' }))
    ).toEqual({ y: 50, labelKey: 'label.allowed-min' });
  });

  it('should read a lone minValue as the allowed min', () => {
    expect(getThresholdReference(params({ minValue: '12' }))).toEqual({
      y: 12,
      labelKey: 'label.allowed-min',
    });
  });

  it('should read a lone maxValue as the allowed max', () => {
    expect(getThresholdReference(params({ maxValue: '99' }))).toEqual({
      y: 99,
      labelKey: 'label.allowed-max',
    });
  });

  it('should ignore numeric parameters that are not bounds', () => {
    expect(
      getThresholdReference(params({ rangeInterval: '1000' }), {
        maxBound: 10500,
      })
    ).toEqual({ y: 10500, labelKey: 'label.learned-baseline' });
    expect(
      getThresholdReference(params({ max: '500', rangeInterval: '1000' }))
    ).toEqual({ y: 500, labelKey: 'label.allowed-max' });
  });

  it('should ignore a parameter saved with an empty value', () => {
    expect(
      getThresholdReference(params({ minValue: '', maxValue: ' ' }))
    ).toBeUndefined();
    expect(
      getThresholdReference(params({ minValue: '', maxValue: '750' }))
    ).toEqual({ y: 750, labelKey: 'label.allowed-max' });
  });

  it('should fall back to the learned bound when no parameter is numeric', () => {
    expect(getThresholdReference([], { maxBound: 10500 })).toEqual({
      y: 10500,
      labelKey: 'label.learned-baseline',
    });
  });

  it('should return undefined when there is nothing to draw', () => {
    expect(getThresholdReference([])).toBeUndefined();
    expect(getThresholdReference(params({ strategy: 'ROWS' }))).toBeUndefined();
  });
});

describe('applyStatusPlacements', () => {
  const series = ['rowCount'];

  // A run that produced no value has no key for the series, so recharts drew
  // nothing at all for it: the run was simply missing from the chart.
  it('should pin an aborted run to the lowest plotted value', () => {
    const data = applyStatusPlacements(
      [
        { name: 1, status: TestCaseStatus.Success, rowCount: 120 },
        { name: 2, status: TestCaseStatus.Success, rowCount: 90 },
        { name: 3, status: TestCaseStatus.Aborted },
      ],
      series
    );

    // Placed on a series of its own, so the line joins measured runs only
    // and an aborted run does not read as a measured drop.
    expect(data[2]).toEqual({
      name: 3,
      status: TestCaseStatus.Aborted,
      [placedSeriesKey('rowCount')]: 90,
      placedKeys: [placedSeriesKey('rowCount')],
    });
  });

  it('should pin a queued run to the expectation line', () => {
    const data = applyStatusPlacements(
      [
        { name: 1, status: TestCaseStatus.Success, rowCount: 120 },
        { name: 2, status: TestCaseStatus.Queued },
      ],
      series,
      10000
    );

    expect(data[1]).toEqual({
      name: 2,
      status: TestCaseStatus.Queued,
      [placedSeriesKey('rowCount')]: 10000,
      placedKeys: [placedSeriesKey('rowCount')],
    });
  });

  // An aborted run that did record a value is plotted where it landed; only
  // a missing value is placed.
  it('should keep a value an aborted run did record', () => {
    const point = { name: 1, status: TestCaseStatus.Aborted, rowCount: 42 };

    expect(
      applyStatusPlacements(
        [{ name: 0, status: TestCaseStatus.Success, rowCount: 10 }, point],
        series
      )[1]
    ).toEqual(point);
  });

  it('should leave a run that plotted a value untouched', () => {
    const point = { name: 1, status: TestCaseStatus.Failed, rowCount: 5 };

    expect(applyStatusPlacements([point], series)).toEqual([point]);
  });

  it('should pin passed and failed runs that reported no value to the expectation line', () => {
    const data = applyStatusPlacements(
      [
        { name: 0, status: TestCaseStatus.Success, rowCount: 40 },
        { name: 1, status: TestCaseStatus.Success },
        { name: 2, status: TestCaseStatus.Failed },
      ],
      series,
      100
    );

    expect(data.map((point) => point[placedSeriesKey(series[0])])).toEqual([
      undefined,
      100,
      100,
    ]);
    expect(data.map((point) => point[series[0]])).toEqual([
      40,
      undefined,
      undefined,
    ]);
  });

  // tableDiff reports its column counts only when the schemas differ, so an
  // older run lacks series a newer one names.
  it('should not place series a passed or failed run that measured others never reported', () => {
    const point = { name: 1, status: TestCaseStatus.Failed, diffCount: 3 };

    expect(
      applyStatusPlacements([point], ['diffCount', 'addedColumns'], 0)
    ).toEqual([point]);
  });

  it('should place runs on the zero line when no run plotted a value and no line exists', () => {
    const data = applyStatusPlacements(
      [
        { name: 1, status: TestCaseStatus.Aborted },
        { name: 2, status: TestCaseStatus.Queued },
      ],
      series
    );

    expect(data.map((point) => point[placedSeriesKey(series[0])])).toEqual([
      0, 0,
    ]);
    expect(data[0][PLACED_KEYS_FIELD]).toEqual(series.map(placedSeriesKey));
  });
});
