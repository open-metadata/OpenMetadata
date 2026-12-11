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
import { Box } from '@openmetadata/ui-core-components';
import { Retry } from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';
import { isEmpty } from 'lodash';
import { FC } from 'react';
import { AIRFLOW_HYBRID, DISABLED } from '../../../constants/constants';
import { useAirflowStatus } from '../../../context/AirflowStatusProvider/AirflowStatusProvider';
import RichTextEditorPreviewerV1 from '../RichTextEditor/RichTextEditorPreviewerV1';
import './airflow-message-banner.less';

interface AirflowMessageBannerProps {
  className?: string;
  /**
   * Shown when the service is unreachable but the status call carried no `reason` — a thrown call
   * has none. Opt-in and caller-supplied, because what to say depends on what the caller left on
   * screen: the agent tabs keep their lists with disabled controls and have to explain that, while
   * the connection setup and success screens have nothing to explain. Omit to keep the original
   * behaviour of rendering nothing without a `reason`.
   */
  unreachableFallbackMessage?: string;
  /**
   * Shown when no pipeline service client is configured. That reads as a *healthy* 200 with
   * `platform` set to `disabled`, so it never reached the unreachable case above and the banner
   * said nothing — while deploy, run and kill all answer 200 without doing anything. Its `reason`
   * is an untranslated server string, hence a caller-supplied message here. Opt-in for the same
   * reason as the unreachable one: the setup and success screens have nothing to explain.
   */
  disabledFallbackMessage?: string;
}

const AirflowMessageBanner: FC<AirflowMessageBannerProps> = ({
  className,
  unreachableFallbackMessage,
  disabledFallbackMessage,
}) => {
  const { reason, isAirflowAvailable, isFetchingStatus, platform } =
    useAirflowStatus();

  if (isFetchingStatus) {
    return null;
  }

  const isPlatformDisabled = platform === DISABLED;

  // For hybrid runner, always show the banner even if status is 200 — but it has nothing to say
  // without a reason. For other platforms, only show when Airflow is not available. A disabled
  // client reports itself available, so it has to be let through here on its own account.
  if (
    !isPlatformDisabled &&
    isAirflowAvailable &&
    (platform !== AIRFLOW_HYBRID || isEmpty(reason))
  ) {
    return null;
  }

  const unreachableMessage = isEmpty(reason)
    ? unreachableFallbackMessage
    : reason;

  const message = isPlatformDisabled
    ? disabledFallbackMessage
    : unreachableMessage;

  if (isEmpty(message)) {
    return null;
  }

  return (
    <Box
      inline
      align="center"
      className={classNames(
        'airflow-message-banner tw:w-full tw:rounded-sm tw:border tw:border-utility-warning-400 tw:bg-utility-warning-50 tw:p-2',
        className
      )}
      data-testid="no-airflow-placeholder"
      gap={4}
      role="status">
      <Retry
        className="align-middle tw:shrink-0 tw:text-utility-warning-400"
        size={24}
      />
      <RichTextEditorPreviewerV1
        enableSeeMoreVariant={false}
        markdown={message ?? ''}
      />
    </Box>
  );
};

export default AirflowMessageBanner;
