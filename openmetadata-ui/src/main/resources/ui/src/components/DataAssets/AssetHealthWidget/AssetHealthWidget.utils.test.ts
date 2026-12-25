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
import {
  ContractExecutionStatus,
  DataContract,
} from '../../../generated/entity/data/dataContract';
import {
  IngestionPipeline,
  PipelineState,
} from '../../../generated/entity/services/ingestionPipelines/ingestionPipeline';
import {
  Severities,
  TestCaseResolutionStatus,
  TestCaseResolutionStatusTypes,
} from '../../../generated/tests/testCaseResolutionStatus';
import { getShortRelativeTime } from '../../../utils/date-time/DateTimeUtils';
import { t } from '../../../utils/i18next/LocalUtil';
import {
  AssetHealthCTAType,
  AssetHealthTone,
} from './AssetHealthWidget.interface';
import {
  getAssetHealthHeader,
  getContractHealthRow,
  getDataObservabilityHealthRow,
  getDataQualityHealthRow,
  getPipelineHealthRow,
  getPipelinesHealthRow,
} from './AssetHealthWidget.utils';

describe('AssetHealthWidget.utils', () => {
  describe('getPipelineHealthRow', () => {
    it('should return a setup CTA row when there is no pipeline run', () => {
      const row = getPipelineHealthRow(undefined);

      expect(row.tone).toBe(AssetHealthTone.Neutral);
      expect(row.cta?.type).toBe(AssetHealthCTAType.LinkPipeline);
      expect(row.badgeLabel).toBeUndefined();
    });

    it('should map the latest successful run to a success tone', () => {
      const row = getPipelineHealthRow({
        pipelineStatuses: [
          { startDate: 1, pipelineState: PipelineState.Failed },
          { startDate: 2, pipelineState: PipelineState.Success },
        ],
      } as IngestionPipeline);

      expect(row.tone).toBe(AssetHealthTone.Success);
      expect(row.cta).toBeUndefined();
    });

    it('should map a running pipeline to an info tone', () => {
      const row = getPipelineHealthRow({
        pipelineStatuses: [
          { startDate: 2, pipelineState: PipelineState.Running },
        ],
      } as IngestionPipeline);

      expect(row.tone).toBe(AssetHealthTone.Info);
    });

    it('should map a stopped pipeline to a warning tone', () => {
      const row = getPipelineHealthRow({
        pipelineStatuses: [
          { startDate: 2, pipelineState: PipelineState.Stopped },
        ],
      } as IngestionPipeline);

      expect(row.tone).toBe(AssetHealthTone.Warning);
    });

    it('should map a failed pipeline to an error tone', () => {
      const row = getPipelineHealthRow({
        pipelineStatuses: [
          { startDate: 2, pipelineState: PipelineState.Failed },
        ],
      } as IngestionPipeline);

      expect(row.tone).toBe(AssetHealthTone.Error);
    });
  });

  describe('getPipelinesHealthRow', () => {
    it('should render the Link pipeline setup row when no pipelines exist', () => {
      const row = getPipelinesHealthRow(undefined);

      expect(row.tone).toBe(AssetHealthTone.Neutral);
      expect(row.cta?.type).toBe(AssetHealthCTAType.LinkPipeline);
      expect(row.badgeLabel).toBeUndefined();
    });

    it('should render the Link pipeline setup row for an empty pipeline list', () => {
      const row = getPipelinesHealthRow([]);

      expect(row.tone).toBe(AssetHealthTone.Neutral);
      expect(row.cta?.type).toBe(AssetHealthCTAType.LinkPipeline);
    });

    it('should surface a failing pipeline even when a healthy one sorts first', () => {
      // Regression: the old code read only data[0] (alphabetically-first pipeline).
      // A service whose second metadata pipeline fails must not show "Healthy".
      const row = getPipelinesHealthRow([
        {
          name: 'a_metadata',
          pipelineStatuses: [
            { startDate: 100, pipelineState: PipelineState.Success },
          ],
        },
        {
          name: 'b_metadata',
          pipelineStatuses: [
            { startDate: 200, pipelineState: PipelineState.Failed },
          ],
        },
      ] as IngestionPipeline[]);

      expect(row.tone).toBe(AssetHealthTone.Error);
      expect(row.badgeLabel).toBe(t('label.failed'));
      expect(row.cta).toBeUndefined();
    });

    it('should show success when every metadata pipeline is healthy', () => {
      const row = getPipelinesHealthRow([
        {
          name: 'a_metadata',
          pipelineStatuses: [
            { startDate: 100, pipelineState: PipelineState.Success },
          ],
        },
        {
          name: 'b_metadata',
          pipelineStatuses: [
            { startDate: 200, pipelineState: PipelineState.Success },
          ],
        },
      ] as IngestionPipeline[]);

      expect(row.tone).toBe(AssetHealthTone.Success);
    });

    it('should not show the Link pipeline setup row when pipelines exist but none has run', () => {
      // "No pipelines" is a setup gap; "pipelines exist but never run" is not — it
      // renders "Not run yet" instead of sending the user to link a pipeline.
      const row = getPipelinesHealthRow([
        { name: 'a_metadata', pipelineStatuses: [] },
        { name: 'b_metadata' },
      ] as IngestionPipeline[]);

      expect(row.tone).toBe(AssetHealthTone.Neutral);
      expect(row.cta).toBeUndefined();
      expect(row.badgeLabel).toBe(t('label.not-run-yet'));
    });

    it('should surface a failing pipeline even when another has never run', () => {
      // Regression: the old code read only data[0]; if that pipeline had no
      // statuses the widget showed the Link pipeline setup row even though a
      // second metadata pipeline was failing.
      const row = getPipelinesHealthRow([
        { name: 'a_metadata', pipelineStatuses: [] },
        {
          name: 'b_metadata',
          pipelineStatuses: [
            { startDate: 200, pipelineState: PipelineState.Failed },
          ],
        },
      ] as IngestionPipeline[]);

      expect(row.tone).toBe(AssetHealthTone.Error);
      expect(row.badgeLabel).toBe(t('label.failed'));
      expect(row.cta).toBeUndefined();
    });

    it('should pick the most recent run when two pipelines share the worst tone', () => {
      // Both pipelines failed, but b ran later — its timestamp should drive the subtitle.
      const earlier = 1_000;
      const later = 2_000;
      const row = getPipelinesHealthRow([
        {
          name: 'a_metadata',
          pipelineStatuses: [
            {
              startDate: earlier,
              endDate: earlier,
              pipelineState: PipelineState.Failed,
            },
          ],
        },
        {
          name: 'b_metadata',
          pipelineStatuses: [
            {
              startDate: later,
              endDate: later,
              pipelineState: PipelineState.Failed,
            },
          ],
        },
      ] as IngestionPipeline[]);

      expect(row.tone).toBe(AssetHealthTone.Error);
      expect(row.subtitle).toBe(
        t('message.last-run-time', { time: getShortRelativeTime(later) })
      );
    });

    it('should prefer a worse tone over a more recent better one', () => {
      // Pipeline A ran more recently and succeeded; pipeline B ran earlier and
      // failed. The widget must report the failure, not the recent success.
      const row = getPipelinesHealthRow([
        {
          name: 'a_metadata',
          pipelineStatuses: [
            { startDate: 2_000, pipelineState: PipelineState.Success },
          ],
        },
        {
          name: 'b_metadata',
          pipelineStatuses: [
            { startDate: 1_000, pipelineState: PipelineState.Failed },
          ],
        },
      ] as IngestionPipeline[]);

      expect(row.tone).toBe(AssetHealthTone.Error);
    });

    it('should rank a partial-success pipeline above a healthy one', () => {
      const row = getPipelinesHealthRow([
        {
          name: 'a_metadata',
          pipelineStatuses: [
            { startDate: 100, pipelineState: PipelineState.Success },
          ],
        },
        {
          name: 'b_metadata',
          pipelineStatuses: [
            { startDate: 200, pipelineState: PipelineState.PartialSuccess },
          ],
        },
      ] as IngestionPipeline[]);

      expect(row.tone).toBe(AssetHealthTone.Warning);
      expect(row.badgeLabel).toBe(t('label.partial-success'));
    });

    it('should rank a failed pipeline above a partial-success one', () => {
      const row = getPipelinesHealthRow([
        {
          name: 'a_metadata',
          pipelineStatuses: [
            { startDate: 200, pipelineState: PipelineState.PartialSuccess },
          ],
        },
        {
          name: 'b_metadata',
          pipelineStatuses: [
            { startDate: 100, pipelineState: PipelineState.Failed },
          ],
        },
      ] as IngestionPipeline[]);

      expect(row.tone).toBe(AssetHealthTone.Error);
    });

    it('should behave like the single-pipeline row when only one pipeline exists', () => {
      const pipeline = {
        name: 'a_metadata',
        pipelineStatuses: [
          { startDate: 1, pipelineState: PipelineState.Running },
        ],
      } as IngestionPipeline;
      const row = getPipelinesHealthRow([pipeline]);

      expect(row.tone).toBe(AssetHealthTone.Info);
      expect(row.cta).toBeUndefined();
    });
  });

  describe('getDataQualityHealthRow', () => {
    it('should return a setup CTA row when the table has no tests', () => {
      const row = getDataQualityHealthRow(false, undefined);

      expect(row.tone).toBe(AssetHealthTone.Neutral);
      expect(row.cta?.type).toBe(AssetHealthCTAType.AddTests);
    });

    it('should be a success tone when all tests pass', () => {
      const row = getDataQualityHealthRow(true, { total: 16, success: 16 });

      expect(row.tone).toBe(AssetHealthTone.Success);
    });

    it('should be an error tone with a failed count when any test fails', () => {
      const row = getDataQualityHealthRow(true, {
        total: 16,
        success: 14,
        failed: 2,
      });

      expect(row.tone).toBe(AssetHealthTone.Error);
      expect(row.badgeLabel).toBe(t('message.count-failed-test', { count: 2 }));
    });

    it('should be an info tone when tests are queued', () => {
      const row = getDataQualityHealthRow(true, {
        total: 16,
        success: 14,
        queued: 2,
      });

      expect(row.tone).toBe(AssetHealthTone.Info);
    });

    it('should be a warning tone when tests are only aborted', () => {
      const row = getDataQualityHealthRow(true, {
        total: 16,
        success: 14,
        aborted: 2,
      });

      expect(row.tone).toBe(AssetHealthTone.Warning);
    });

    it('should be a warning tone when success is below total without a known failure bucket', () => {
      const row = getDataQualityHealthRow(true, { total: 16, success: 14 });

      expect(row.tone).toBe(AssetHealthTone.Warning);
    });
  });

  describe('getDataObservabilityHealthRow', () => {
    it('should return a setup CTA row when the entity has no tests', () => {
      const row = getDataObservabilityHealthRow(false, [], 0);

      expect(row.tone).toBe(AssetHealthTone.Neutral);
      expect(row.cta?.type).toBe(AssetHealthCTAType.EnableObservability);
    });

    it('should be a success tone when there are no unresolved incidents', () => {
      const row = getDataObservabilityHealthRow(
        true,
        [
          {
            testCaseResolutionStatusType:
              TestCaseResolutionStatusTypes.Resolved,
          },
        ],
        0
      );

      expect(row.tone).toBe(AssetHealthTone.Success);
    });

    it('should omit the subtitle when there are no incidents to date', () => {
      const row = getDataObservabilityHealthRow(true, [], 0);

      expect(row.tone).toBe(AssetHealthTone.Success);
      expect(row.subtitle).toBe('');
    });

    it('should be a warning tone for a low-severity unresolved incident', () => {
      const row = getDataObservabilityHealthRow(
        true,
        [
          {
            testCaseResolutionStatusType: TestCaseResolutionStatusTypes.New,
            severity: Severities.Severity4,
          } as TestCaseResolutionStatus,
        ],
        1
      );

      expect(row.tone).toBe(AssetHealthTone.Warning);
      expect(row.subtitle).toBe('');
    });

    it('should escalate to an error tone for a high-severity incident', () => {
      const row = getDataObservabilityHealthRow(
        true,
        [
          {
            testCaseResolutionStatusType: TestCaseResolutionStatusTypes.New,
            severity: Severities.Severity1,
          } as TestCaseResolutionStatus,
        ],
        1
      );

      expect(row.tone).toBe(AssetHealthTone.Error);
    });

    it('should badge the server open-incident count, not the fetched page length', () => {
      // The page is capped at the limit, but paging.total reports the true open count.
      const page = Array.from({ length: 50 }, () => ({
        testCaseResolutionStatusType: TestCaseResolutionStatusTypes.New,
        severity: Severities.Severity4,
      })) as TestCaseResolutionStatus[];

      const row = getDataObservabilityHealthRow(true, page, 60);

      expect(row.tone).toBe(AssetHealthTone.Warning);
      expect(row.badgeLabel).toBe(t('message.count-anomaly', { count: 60 }));
    });

    it('should not let resolved records mixed into the page undercount the badge', () => {
      // Regression: the page used to be fetched without a status filter, so a Resolved
      // record could occupy the page ahead of an open incident and dilute the count.
      const page = [
        {
          testCaseResolutionStatusType: TestCaseResolutionStatusTypes.Resolved,
        },
        {
          testCaseResolutionStatusType: TestCaseResolutionStatusTypes.New,
          severity: Severities.Severity4,
        } as TestCaseResolutionStatus,
      ];
      // paging.total is the true open count (3), unaffected by the Resolved row on the page.
      const row = getDataObservabilityHealthRow(true, page, 3);

      expect(row.tone).toBe(AssetHealthTone.Warning);
      expect(row.badgeLabel).toBe(t('message.count-anomaly', { count: 3 }));
    });

    it('should never render No anomalies when open incidents exist off-page', () => {
      // Regression for the false all-clear: a page that happened to be all Resolved used
      // to make the row green while older open incidents lingered off-page. The open
      // count now drives the zero-check, so the row stays a warning/error.
      const page = [
        {
          testCaseResolutionStatusType: TestCaseResolutionStatusTypes.Resolved,
        },
        {
          testCaseResolutionStatusType: TestCaseResolutionStatusTypes.Resolved,
        },
      ];

      const row = getDataObservabilityHealthRow(true, page, 5);

      expect(row.tone).not.toBe(AssetHealthTone.Success);
      expect(row.badgeLabel).toBe(t('message.count-anomaly', { count: 5 }));
    });

    it('should stay a warning when the open count exceeds the page and none are high-severity', () => {
      const page = [
        {
          testCaseResolutionStatusType: TestCaseResolutionStatusTypes.ACK,
          severity: Severities.Severity4,
        } as TestCaseResolutionStatus,
      ];

      const row = getDataObservabilityHealthRow(true, page, 50);

      expect(row.tone).toBe(AssetHealthTone.Warning);
      expect(row.badgeLabel).toBe(t('message.count-anomaly', { count: 50 }));
    });

    it('should count the open records on the page when the server sends no total', () => {
      const page = [
        {
          testCaseResolutionStatusType: TestCaseResolutionStatusTypes.Resolved,
        },
        {
          testCaseResolutionStatusType: TestCaseResolutionStatusTypes.New,
          severity: Severities.Severity4,
        } as TestCaseResolutionStatus,
      ];

      const row = getDataObservabilityHealthRow(true, page, undefined);

      expect(row.tone).toBe(AssetHealthTone.Warning);
      expect(row.badgeLabel).toBe(t('message.count-anomaly', { count: 1 }));
    });
  });

  describe('getContractHealthRow', () => {
    it('should return a setup CTA row when there is no contract', () => {
      const row = getContractHealthRow(undefined);

      expect(row.tone).toBe(AssetHealthTone.Neutral);
      expect(row.cta?.type).toBe(AssetHealthCTAType.CreateContract);
    });

    it('should show not-run-yet without a CTA for a contract that has never run', () => {
      const row = getContractHealthRow({
        name: 'inherited',
      } as DataContract);

      expect(row.tone).toBe(AssetHealthTone.Neutral);
      expect(row.cta).toBeUndefined();
      expect(row.badgeLabel).toBe(t('label.not-run-yet'));
    });

    it('should map a failed contract to a breach (error tone)', () => {
      const row = getContractHealthRow({
        latestResult: { status: ContractExecutionStatus.Failed },
      } as DataContract);

      expect(row.tone).toBe(AssetHealthTone.Error);
      expect(row.badgeLabel).toBe(t('label.breach'));
    });

    it('should map an aborted contract to a failed-to-run (error tone)', () => {
      const row = getContractHealthRow({
        latestResult: { status: ContractExecutionStatus.Aborted },
      } as DataContract);

      expect(row.tone).toBe(AssetHealthTone.Error);
      expect(row.badgeLabel).toBe(t('label.failed-to-run'));
    });

    it('should map a running contract to an info tone', () => {
      const row = getContractHealthRow({
        latestResult: { status: ContractExecutionStatus.Running },
      } as DataContract);

      expect(row.tone).toBe(AssetHealthTone.Info);
    });

    it('should map a successful contract to a success tone', () => {
      const row = getContractHealthRow({
        latestResult: { status: ContractExecutionStatus.Success },
      } as DataContract);

      expect(row.tone).toBe(AssetHealthTone.Success);
    });

    it('should map a partial-success contract to a warning tone', () => {
      const row = getContractHealthRow({
        latestResult: { status: ContractExecutionStatus.PartialSuccess },
      } as DataContract);

      expect(row.tone).toBe(AssetHealthTone.Warning);
      expect(row.badgeLabel).toBe(t('label.partial-success'));
    });

    it('should omit the subtitle when the result has no message or timestamp', () => {
      const row = getContractHealthRow({
        latestResult: { status: ContractExecutionStatus.Success },
      } as DataContract);

      expect(row.subtitle).toBe('');
    });
  });

  describe('getAssetHealthHeader', () => {
    const successRow = getDataQualityHealthRow(true, { total: 1, success: 1 });
    const errorRow = getDataQualityHealthRow(true, { total: 1, failed: 1 });
    const warningRow = getDataQualityHealthRow(true, {
      total: 1,
      success: 0,
      aborted: 1,
    });
    const infoRow = getDataQualityHealthRow(true, {
      total: 1,
      success: 0,
      queued: 1,
    });
    const setupRow = getDataQualityHealthRow(false, undefined);
    const notRunRow = getContractHealthRow({
      name: 'inherited',
    } as DataContract);

    it('should be Not set up when every row is unconfigured', () => {
      const header = getAssetHealthHeader([setupRow, setupRow]);

      expect(header.tone).toBe(AssetHealthTone.Neutral);
      expect(header.labelKey).toBe('label.not-set-up');
    });

    it('should be All clear when all configured rows are healthy', () => {
      const header = getAssetHealthHeader([successRow, successRow, setupRow]);

      expect(header.tone).toBe(AssetHealthTone.Success);
      expect(header.labelKey).toBe('label.all-clear');
    });

    it('should be Not run yet when the only configured row has never run', () => {
      const header = getAssetHealthHeader([notRunRow, setupRow]);

      expect(header.tone).toBe(AssetHealthTone.Neutral);
      expect(header.labelKey).toBe('label.not-run-yet');
    });

    it('should ignore a never-run row when another configured row has a result', () => {
      const header = getAssetHealthHeader([notRunRow, successRow]);

      expect(header.tone).toBe(AssetHealthTone.Success);
      expect(header.labelKey).toBe('label.all-clear');
    });

    it('should be Attention with an error tone for a single error', () => {
      const header = getAssetHealthHeader([successRow, errorRow]);

      expect(header.tone).toBe(AssetHealthTone.Error);
      expect(header.labelKey).toBe('label.attention');
    });

    it('should be Attention with a warning tone for a warning with no error', () => {
      const header = getAssetHealthHeader([successRow, warningRow]);

      expect(header.tone).toBe(AssetHealthTone.Warning);
      expect(header.labelKey).toBe('label.attention');
    });

    it('should escalate to Critical for two or more errors', () => {
      const header = getAssetHealthHeader([errorRow, errorRow, successRow]);

      expect(header.labelKey).toBe('label.critical');
    });

    it('should be Running when something is in progress and nothing is wrong', () => {
      const header = getAssetHealthHeader([successRow, infoRow]);

      expect(header.tone).toBe(AssetHealthTone.Info);
      expect(header.labelKey).toBe('label.running');
    });
  });
});
