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

import { ButtonUtility } from '@openmetadata/ui-core-components';
import { XClose } from '@openmetadata/ui-core-components/icons';
import { useTranslation } from 'react-i18next';
import { BpmnModel, ShapeInfo } from '../ProcessCanvas/bpmn.types';
import { OM_PROPERTIES } from '../ProcessCanvas/bpmnEdit.constants';
import { readDetails } from '../ProcessCanvas/bpmnRead.utils';
import { accessibleName } from '../ProcessCanvas/ProcessCanvas.utils';
import LinkedAssetCard from './LinkedAssetCard';
import { healthNote, LinkedAsset } from './linkedAssets.utils';

interface SelectedStepProps {
  step: ShapeInfo;
  model: BpmnModel;
  doc: XMLDocument;
  assets: readonly LinkedAsset[];
  onClose: () => void;
}

/** The step picked on the canvas: where it sits, who does it, and the data it touches. */
const SelectedStep = ({
  step,
  model,
  doc,
  assets,
  onClose,
}: SelectedStepProps) => {
  const { t } = useTranslation();
  const { properties, documentation } = readDetails(doc, step.id);
  const typeLabel = accessibleName({ ...step, name: undefined }, t);
  const lane = model.shapes.get(step.laneIds[0] ?? '');
  const performer = properties[OM_PROPERTIES.performer];
  const target = properties[OM_PROPERTIES.targetTime];
  const facts = [
    lane && t('label.lane-value', { value: lane.name || lane.id }),
    performer && t('label.performer-value', { value: performer }),
    target && t('label.target-value', { value: target }),
  ].filter(Boolean);
  const stepAssets = assets.filter(({ elementIds }) =>
    elementIds.includes(step.id)
  );

  return (
    <section
      aria-label={t('label.selected-step')}
      className="tw:flex tw:flex-col tw:gap-2.5 tw:rounded-[10px] tw:border tw:border-utility-brand-200 tw:bg-utility-brand-50 tw:p-3"
      data-testid="process-view-step">
      <div className="tw:flex tw:items-start tw:gap-2">
        <div className="tw:flex tw:min-w-0 tw:flex-1 tw:flex-col tw:gap-0.5">
          <span className="tw:text-xs tw:font-medium tw:text-brand-secondary">
            {t('label.selected-step-type', { type: typeLabel })}
          </span>
          <span className="tw:text-[15px] tw:font-semibold tw:text-primary">
            {step.name || typeLabel}
          </span>
          <span className="tw:text-[13px] tw:text-tertiary">
            {facts.length > 0
              ? facts.join(' · ')
              : t('message.bpmn-step-no-lane-or-performer')}
          </span>
        </div>
        <ButtonUtility
          color="tertiary"
          data-testid="process-view-step-close"
          icon={XClose}
          size="sm"
          tooltip={t('label.clear-selection')}
          onClick={onClose}
        />
      </div>
      {documentation && (
        <p className="tw:m-0 tw:text-[13px] tw:leading-[19px] tw:text-secondary">
          {documentation}
        </p>
      )}
      {stepAssets.length > 0 ? (
        stepAssets.map((asset) => (
          <LinkedAssetCard
            asset={asset}
            key={asset.entity.id}
            note={healthNote(asset, t)}
          />
        ))
      ) : (
        <span className="tw:text-[13px] tw:text-tertiary">
          {t('message.bpmn-step-no-data-assets')}
        </span>
      )}
    </section>
  );
};

export default SelectedStep;
