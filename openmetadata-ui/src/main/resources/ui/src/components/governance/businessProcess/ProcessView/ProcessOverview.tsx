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

import classNames from 'classnames';
import { Divider } from '@openmetadata/ui-core-components';
import { useTranslation } from 'react-i18next';
import { BusinessProcess } from '../../../../generated/entity/data/businessProcess';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { BpmnModel } from '../ProcessCanvas/bpmn.types';
import { HEALTH_CLASSES } from '../ProcessCanvas/linkedData.constants';
import { HealthDot } from '../ProcessCanvas/LinkedDataMark';
import ProcessCountCards from '../ProcessPropertiesPanel/ProcessCountCards';
import { CATEGORY_LABELS } from '../ProcessPropertiesPanel/ProcessPropertiesPanel.constants';
import { ProcessCounts } from '../ProcessPropertiesPanel/ProcessPropertiesPanel.types';
import { healthNote, healthOf, LinkedAsset } from './linkedAssets.utils';
import { NO_VALUE } from './ProcessView.constants';
import { healthHint, quoteStepNames } from './ProcessView.utils';

interface ProcessOverviewProps {
  businessProcess: BusinessProcess;
  counts: ProcessCounts;
  model?: BpmnModel;
  /** undefined while their health is read */
  assets?: readonly LinkedAsset[];
  onSelectStep: (elementId: string) => void;
}

/** What the process is, who owns it, how big it is, and which of its data needs attention. */
const ProcessOverview = ({
  businessProcess,
  counts,
  model,
  assets,
  onSelectStep,
}: ProcessOverviewProps) => {
  const { t } = useTranslation();
  const { description, domains, owners, processCategory, name } =
    businessProcess;
  const facts = [
    [t('label.domain'), domains?.[0] && getEntityName(domains[0])],
    [t('label.owner'), owners?.[0] && getEntityName(owners[0])],
    [
      t('label.process-type'),
      processCategory && t(CATEGORY_LABELS[processCategory]),
    ],
    [t('label.process-id'), name],
  ] as const;
  const stepName = (id: string) => {
    const shape = model?.shapes.get(id);

    return shape?.name || id;
  };

  return (
    <div
      className="tw:flex tw:flex-col tw:gap-4"
      data-testid="process-overview">
      <p className="tw:m-0 tw:text-sm tw:leading-[21px] tw:text-pretty tw:text-secondary">
        {description || t('message.bpmn-no-description-yet')}
      </p>
      <dl className="tw:m-0 tw:grid tw:grid-cols-[110px_minmax(0,1fr)] tw:gap-x-3 tw:gap-y-2 tw:text-sm">
        {facts.map(([label, value]) => (
          <div className="tw:contents" key={label}>
            <dt className="tw:text-tertiary">{label}</dt>
            <dd className="tw:m-0 tw:truncate tw:font-medium tw:text-primary">
              {value || NO_VALUE}
            </dd>
          </div>
        ))}
      </dl>
      <ProcessCountCards counts={counts} />
      <Divider />
      <div className="tw:flex tw:flex-col tw:gap-0.5">
        <span className="tw:text-sm tw:font-semibold tw:text-primary">
          {t('label.bpmn-data-health')}
        </span>
        <span
          className="tw:text-[13px] tw:text-tertiary"
          data-testid="process-health-hint">
          {assets && healthHint(assets, t)}
        </span>
      </div>
      {assets
        ?.filter((asset) => healthOf(asset) !== 'pass')
        .map((asset) => {
          const health = healthOf(asset);
          const classes = HEALTH_CLASSES[health];

          return (
            <button
              className={classNames(
                'tw:flex tw:cursor-pointer tw:items-start tw:gap-2.5 tw:rounded-[10px] tw:border tw:px-3 tw:py-2.5 tw:text-left',
                'tw:outline-focus-ring tw:focus-visible:outline-2 tw:focus-visible:outline-offset-2',
                classes.border,
                classes.tint
              )}
              data-testid={`process-health-issue-${asset.entity.id}`}
              key={asset.entity.id}
              type="button"
              onClick={() => onSelectStep(asset.elementIds[0])}>
              <HealthDot className="tw:mt-1.5 tw:size-2" health={health} />
              <span className="tw:flex tw:min-w-0 tw:flex-col tw:gap-0.5">
                <span className={`tw:text-sm tw:font-semibold ${classes.text}`}>
                  {t('message.bpmn-asset-issue', {
                    name: getEntityName(asset.entity),
                    note: healthNote(asset, t),
                  })}
                </span>
                <span className="tw:text-[13px] tw:text-secondary">
                  {t('message.bpmn-puts-steps-at-risk', {
                    steps: quoteStepNames(asset.elementIds.map(stepName)),
                  })}
                </span>
              </span>
            </button>
          );
        })}
    </div>
  );
};

export default ProcessOverview;
