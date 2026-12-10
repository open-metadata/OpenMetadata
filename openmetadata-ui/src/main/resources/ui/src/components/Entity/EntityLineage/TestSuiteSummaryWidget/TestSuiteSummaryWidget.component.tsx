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
import { Skeleton } from '@openmetadata/ui-core-components';
import classNames from 'classnames';
import { TestSummary } from '../../../../generated/tests/testCase';

const PROFILER_ITEM_CLASS =
  'profiler-item tw:flex tw:h-20 tw:w-25 tw:cursor-pointer tw:flex-col tw:items-center tw:justify-center tw:rounded-[10px] tw:text-center';

const TestSuiteSummaryWidget = ({
  summary,
  isLoading,
  size = 'medium',
}: {
  summary?: TestSummary;
  isLoading?: boolean;
  size?: 'medium' | 'small';
}) => {
  if (isLoading) {
    return <Skeleton height={36} variant="rounded" width={72} />;
  }

  return (
    <div className="d-flex justify-end">
      <div
        className={classNames(
          PROFILER_ITEM_CLASS,
          'green tw:bg-success-primary',
          size
        )}
        data-testid="test-passed">
        <div className="font-medium" data-testid="test-passed-value">
          {summary?.success ?? 0}
        </div>
      </div>
      <div
        className={classNames(
          PROFILER_ITEM_CLASS,
          'amber tw:bg-warning-primary',
          size
        )}
        data-testid="test-aborted">
        <div className="font-medium" data-testid="test-aborted-value">
          {summary?.aborted ?? 0}
        </div>
      </div>
      <div
        className={classNames(
          PROFILER_ITEM_CLASS,
          'red tw:bg-error-primary',
          size
        )}
        data-testid="test-failed">
        <div className="font-medium" data-testid="test-failed-value">
          {summary?.failed ?? 0}
        </div>
      </div>
    </div>
  );
};

export default TestSuiteSummaryWidget;
