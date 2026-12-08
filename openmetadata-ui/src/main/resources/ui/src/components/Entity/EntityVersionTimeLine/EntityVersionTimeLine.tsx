/*
 *  Copyright 2022 Collate.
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
  Box,
  Button,
  ButtonUtility,
  Tooltip,
  Typography,
} from '@openmetadata/ui-core-components';
import { XClose } from '@openmetadata/ui-core-components/icons';
import { useEffect, useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { useLimitStore } from '../../../context/LimitsProvider/useLimitsStore';
import { EntityHistory } from '../../../generated/type/entityHistory';
import { renderVersionButton } from '../../../utils/EntityVersionUtils';
import { getSettingsLink } from '../../../utils/SettingsModalLinkUtils';
import { EntityVersionTimelineProps } from './EntityVersionTimeline.interface';

const EntityVersionTimeLine: React.FC<EntityVersionTimelineProps> = ({
  versionList = {} as EntityHistory,
  currentVersion,
  versionHandler,
  onBack,
  entityType,
}) => {
  const { t } = useTranslation();

  const { resourceLimit, getResourceLimit } = useLimitStore();

  useEffect(() => {
    entityType && getResourceLimit(entityType);
  }, [entityType]);

  const { configuredLimit: { maxVersions } = { maxVersions: -1 } } =
    resourceLimit[entityType ?? ''] ?? {};

  const versions = useMemo(() => {
    const maxAllowed = maxVersions ?? -1;
    let versions = versionList.versions ?? [];

    let hiddenVersions = [];

    if (maxAllowed > 0) {
      versions = versionList.versions?.slice(0, maxAllowed) ?? [];
      hiddenVersions = versionList.versions?.slice(maxAllowed) ?? [];
    }

    return (
      <div className="relative h-full">
        {versions.length ? (
          <div className="timeline-content cursor-pointer">
            <div className="timeline-wrapper">
              <span className="timeline-line-se" />
            </div>
          </div>
        ) : null}

        {versions?.map((v) => {
          return renderVersionButton(v, currentVersion, versionHandler);
        })}
        {hiddenVersions?.length > 0 ? (
          <>
            <Tooltip
              excludeTriggerFromTabOrder
              title={`+${hiddenVersions.length} more versions`}
              triggerClassName="tw:block">
              <div className="version-hidden tw:pointer-events-none tw:blur-[2px] tw:select-none tw:[mask-image:linear-gradient(to_bottom,rgb(0_0_0/0.9),rgb(0_0_0/0))]">
                {hiddenVersions.map((v) =>
                  renderVersionButton(v, currentVersion, versionHandler)
                )}
              </div>
            </Tooltip>
            <div className="version-pricing-reached tw:absolute tw:bottom-0 tw:box-border tw:rounded-xl tw:border tw:border-utility-blue-500 tw:bg-utility-blue-dark-50 tw:p-4 tw:text-center">
              <Typography as="h4" className="font-medium">
                {t('message.unlock-all-version-history')}
              </Typography>
              <Typography className="font-normal" color="secondary">
                {t('message.upgrade-to-paid-plan-for-version-history')}
              </Typography>

              <Button
                className="m-t-lg tw:w-full"
                color="primary"
                href={getSettingsLink('/settings/billing/plans')}>
                {t('label.see-upgrade-option-plural')}
              </Button>
            </div>
          </>
        ) : null}
      </div>
    );
  }, [versionList, currentVersion, versionHandler]);

  return (
    <aside
      aria-label={t('label.version-plural-history')}
      className="versions-list-container"
      data-testid="versions-list-container"
      role="dialog">
      <div className="versions-list-header">
        <Box align="center" className="p-b-xss" justify="between">
          <Typography className="font-medium tw:text-primary">
            {t('label.version-plural-history')}
          </Typography>
          <ButtonUtility
            icon={XClose}
            size="lg"
            tooltip={t('label.close')}
            onClick={onBack}
          />
        </Box>
      </div>
      <div className="versions-list-body">{versions}</div>
    </aside>
  );
};

export default EntityVersionTimeLine;
