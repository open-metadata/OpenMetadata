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
import { useTranslation } from 'react-i18next';
import { ACTIVITY_KINDS } from './bpmnEdit.constants';
import {
  HEALTH_CLASSES,
  HEALTH_LABEL_KEYS,
  LINKED_DATA_HEALTHS,
  MAX_CANVAS_CHIPS,
} from './linkedData.constants';
import { DataHealth, LinkedDataMark as Mark } from './ProcessCanvas.types';

/** Chips start below an activity's box, and below the outside label of an event or gateway. */
const ACTIVITY_CHIP_GAP = 7;
const LABELLED_CHIP_GAP = 26;

export const HealthDot = ({
  health,
  className = 'tw:size-1.5',
}: {
  health: DataHealth;
  className?: string;
}) => (
  <span
    aria-hidden
    className={`tw:shrink-0 tw:rounded-full ${className} ${HEALTH_CLASSES[health].dot}`}
  />
);

interface LinkedDataMarkProps {
  mark: Mark;
  kind: string;
  height: number;
}

/** A ring in the colour of the element's worst asset, and its first assets named underneath. */
export const LinkedDataMark = ({ mark, kind, height }: LinkedDataMarkProps) => {
  const isActivity = ACTIVITY_KINDS.has(kind);

  return (
    <div
      className="tw:pointer-events-none tw:absolute tw:inset-0"
      data-testid="linked-data-mark">
      <div
        className={`tw:absolute tw:-inset-[5px] tw:border-2 ${
          isActivity ? 'tw:rounded-[14px]' : 'tw:rounded-lg'
        } ${HEALTH_CLASSES[mark.health].ring}`}
        data-health={mark.health}
      />
      <div
        className="tw:absolute tw:left-0 tw:flex tw:w-max tw:flex-col tw:gap-[3px]"
        style={{
          top: height + (isActivity ? ACTIVITY_CHIP_GAP : LABELLED_CHIP_GAP),
        }}>
        {mark.assets.slice(0, MAX_CANVAS_CHIPS).map(({ id, name, health }) => (
          <span
            className={classNames(
              'tw:flex tw:items-center tw:gap-[5px] tw:rounded-full tw:border tw:bg-primary tw:py-px tw:pr-[7px] tw:pl-1.5',
              'tw:text-[11px] tw:leading-4 tw:font-medium tw:shadow-xs',
              HEALTH_CLASSES[health].border,
              HEALTH_CLASSES[health].text
            )}
            data-health={health}
            key={id}>
            <HealthDot health={health} />
            {name}
          </span>
        ))}
      </div>
    </div>
  );
};

/** The key to the colours of the linked data marks. */
export const LinkedDataLegend = () => {
  const { t } = useTranslation();

  return (
    <div
      className={classNames(
        'tw:pointer-events-none tw:absolute tw:top-4 tw:left-4 tw:z-10 tw:flex tw:items-center tw:gap-3 tw:rounded-full',
        'tw:border tw:border-secondary tw:bg-primary tw:px-3 tw:py-1.5 tw:text-xs tw:font-medium tw:text-secondary tw:shadow-xs'
      )}
      data-testid="linked-data-legend">
      <span>{t('label.linked-data')}</span>
      {LINKED_DATA_HEALTHS.map((health) => (
        <span className="tw:flex tw:items-center tw:gap-[5px]" key={health}>
          <HealthDot health={health} />
          {t(HEALTH_LABEL_KEYS[health])}
        </span>
      ))}
    </div>
  );
};
