/*
 *  Copyright 2026 Collate.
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
import { Badge, Box, Typography } from '@openmetadata/ui-core-components';
import { useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { EntityType } from '../../../../enums/entity.enum';
import { BusinessProcessUsage } from '../../../../generated/api/data/businessProcessUsage';
import { getBusinessProcessesLinkedTo } from '../../../../rest/businessProcessAPI';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { getEntityDetailsPath } from '../../../../utils/RouterUtils';
import { useGenericContext } from '../../../Customization/GenericProvider/GenericContext';
import { STEP_PARAM } from '../../../governance/businessProcess/ProcessView/ProcessView.constants';
import { CommonWidgetComponent, GenericEntity } from '../CommonWidgets.types';
import { PROCESS_ACCESS_LABEL_KEYS } from './ProcessesWidget.constants';

const ProcessUsage = ({
  businessProcess,
  steps,
  stepCount,
}: BusinessProcessUsage) => {
  const { t } = useTranslation();

  return (
    <Box
      data-testid={`process-usage-${businessProcess.id}`}
      direction="col"
      gap={1}>
      <Link
        className="tw:text-sm tw:font-semibold tw:text-brand-secondary"
        to={{
          pathname: getEntityDetailsPath(
            EntityType.BUSINESS_PROCESS,
            businessProcess.fullyQualifiedName ?? ''
          ),
          search: steps[0]
            ? `?${STEP_PARAM}=${encodeURIComponent(steps[0].id)}`
            : '',
        }}>
        {getEntityName(businessProcess)}
      </Link>
      <Box gap={1} wrap="wrap">
        {steps.map(({ id, name, access }) => (
          <Badge color="gray" key={`${id}:${access}`} size="sm">
            {`${name ?? id} · ${t(PROCESS_ACCESS_LABEL_KEYS[access])}`}
          </Badge>
        ))}
        {stepCount > steps.length && (
          <Typography className="tw:text-secondary" size="text-xs">
            {t('label.plus-count-more', { count: stepCount - steps.length })}
          </Typography>
        )}
      </Box>
    </Box>
  );
};

export const ProcessesWidget: CommonWidgetComponent = ({ entityType }) => {
  const { t } = useTranslation();
  const { data } = useGenericContext<GenericEntity>();
  const { data: usages, isLoading } = useQuery({
    queryKey: ['businessProcessUsages', entityType, data.id],
    queryFn: () => getBusinessProcessesLinkedTo(entityType, data.id),
  });

  return (
    <Box
      className="tw:rounded-xl tw:border tw:border-secondary tw:bg-primary tw:p-4 tw:shadow-xs"
      data-testid="processes-widget"
      direction="col"
      gap={3}>
      <Typography className="tw:text-primary" size="text-sm" weight="semibold">
        {t('label.used-in-business-processes')}
      </Typography>
      {!isLoading && !usages?.data.length ? (
        <Typography className="tw:text-secondary" size="text-sm">
          {t('message.business-process-widget-empty')}
        </Typography>
      ) : (
        usages?.data.map((usage) => (
          <ProcessUsage key={usage.businessProcess.id} {...usage} />
        ))
      )}
    </Box>
  );
};
