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
import { DescriptionStyleIllustrationProps } from './AddDescriptionWidgetTabContent.interface';

const LINE = 'tw:h-1 tw:rounded-sm tw:bg-quaternary';
const HEADING = 'tw:h-1.5 tw:rounded-sm tw:bg-tertiary';

export const DescriptionStyleIllustration = ({
  style,
  isSelected,
}: DescriptionStyleIllustrationProps) => (
  <div
    aria-hidden
    className={classNames(
      'tw:flex tw:h-28 tw:rounded-lg tw:p-3',
      isSelected ? 'tw:bg-brand-primary' : 'tw:bg-secondary'
    )}>
    <div
      className={classNames(
        'tw:flex tw:flex-1 tw:flex-col tw:gap-1.5 tw:rounded-md tw:border tw:bg-primary tw:p-2.5',
        isSelected ? 'tw:border-brand' : 'tw:border-secondary'
      )}>
      <div className="tw:flex tw:items-center tw:gap-1">
        <span className={classNames(HEADING, 'tw:w-1/5')} />
        <span className="tw:size-1.5 tw:rounded-xs tw:border tw:border-secondary" />
        <span className="tw:size-1.5 tw:rounded-xs tw:border tw:border-secondary" />
      </div>
      <span className={classNames(HEADING, 'tw:w-1/3')} />
      <span className={LINE} />
      <span className={classNames(LINE, 'tw:w-11/12')} />
      {style === 'compact' ? (
        <>
          <span className={classNames(LINE, 'tw:w-3/4 tw:opacity-40')} />
          <span className="tw:mt-auto tw:h-1 tw:w-1/6 tw:rounded-sm tw:bg-brand-solid" />
        </>
      ) : (
        <>
          <span className={classNames(LINE, 'tw:w-1/2')} />
          <span className={classNames(HEADING, 'tw:w-1/4')} />
          <span className={LINE} />
          <span className={classNames(LINE, 'tw:w-3/4')} />
        </>
      )}
    </div>
  </div>
);
