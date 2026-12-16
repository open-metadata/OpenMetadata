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
  inline = false,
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
    const all = versionList.versions ?? [];
    const visible = maxAllowed > 0 ? all.slice(0, maxAllowed) : all;
    const hidden = maxAllowed > 0 ? all.slice(maxAllowed) : [];
    // The history API lists versions newest first.
    const renderRow = (v: string, index: number, isVisible: boolean) =>
      renderVersionButton(v, currentVersion, versionHandler, undefined, {
        isCurrent: isVisible && index === 0,
        // The blurred hidden rows continue the line below the last visible one.
        hasNext: isVisible && index === visible.length - 1 && hidden.length > 0,
      });

    return (
      <div className="tw:relative tw:h-full">
        <div>{visible.map((v, i) => renderRow(v, i, true))}</div>
        {hidden.length > 0 ? (
          <>
            <Tooltip
              excludeTriggerFromTabOrder
              title={`+${hidden.length} more versions`}
              triggerClassName="tw:block">
              <div className="version-hidden tw:pointer-events-none tw:blur-[2px] tw:select-none tw:[mask-image:linear-gradient(to_bottom,rgb(0_0_0/0.9),rgb(0_0_0/0))]">
                {hidden.map((v, i) => renderRow(v, i, false))}
              </div>
            </Tooltip>
            <div className="version-pricing-reached tw:absolute tw:bottom-0 tw:box-border tw:rounded-xl tw:border tw:border-utility-blue-500 tw:bg-utility-blue-dark-50 tw:p-4 tw:text-center">
              <Typography as="h4" weight="medium">
                {t('message.unlock-all-version-history')}
              </Typography>
              <Typography color="secondary">
                {t('message.upgrade-to-paid-plan-for-version-history')}
              </Typography>

              <Button
                className="tw:mt-4 tw:w-full"
                color="primary"
                href={getSettingsLink('/settings/billing/plans')}>
                {t('label.see-upgrade-option-plural')}
              </Button>
            </div>
          </>
        ) : null}
      </div>
    );
  }, [versionList, currentVersion, versionHandler, maxVersions, t]);

  return (
    // Default: the legacy overlay fixed to the viewport edge (LESS `versions-list-container`),
    // with the page reserving room via `version-data`. `inline` renders panel content for a
    // layout's right panel.
    <section
      aria-label={t('label.version-plural-history')}
      className={
        inline
          ? 'tw:flex tw:h-full tw:min-h-0 tw:flex-col tw:border-l tw:border-secondary'
          : 'versions-list-container'
      }
      data-testid="versions-list-container"
      role={inline ? undefined : 'dialog'}>
      {/* versions-list-header is a hook Collate's AskCollate spec still
          targets; drop it with the LESS file (collate#9695). */}
      <header className="versions-list-header tw:border-b tw:border-secondary tw:px-4 tw:py-3">
        <Box align="center" justify="between">
          <Typography size="text-md" weight="semibold">
            {t('label.version-plural-history')}
          </Typography>
          <ButtonUtility
            data-testid="version-history-close"
            icon={XClose}
            size="lg"
            tooltip={t('label.close')}
            onClick={onBack}
          />
        </Box>
      </header>
      <div className="versions-list-body tw:min-h-0 tw:flex-1 tw:overflow-auto tw:p-4">
        {versions}
      </div>
    </section>
  );
};

export default EntityVersionTimeLine;
