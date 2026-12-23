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
import {
  Box,
  RadioButtonBase,
  RadioGroup,
  Typography,
} from '@openmetadata/ui-core-components';
import { InfoCircle } from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';
import { Radio } from 'react-aria-components';
import { useTranslation } from 'react-i18next';
import { WidgetStylePickerProps } from './WidgetStylePicker.interface';

export const WidgetStylePicker = <T extends string>({
  options,
  value,
  renderIllustration,
  onChange,
}: WidgetStylePickerProps<T>) => {
  const { t } = useTranslation();

  return (
    <RadioGroup
      aria-label={t('label.widget-style')}
      className="tw:grid tw:grid-cols-2 tw:gap-x-3 tw:gap-y-2"
      value={value ?? null}
      onChange={(style) => onChange(style as T)}>
      {/* Subgrid rows line the cards and hints up across columns, so a hint
          that wraps does not leave the cards at different heights. */}
      {options.map((option) => (
        <div
          className="tw:row-span-2 tw:grid tw:grid-rows-subgrid"
          key={option.id}>
          <Radio
            className={({ isSelected, isFocusVisible }) =>
              classNames(
                'tw:relative tw:flex tw:cursor-pointer tw:flex-col tw:gap-3 tw:rounded-xl tw:border tw:bg-primary tw:p-3 tw:outline-focus-ring',
                isSelected
                  ? 'tw:border-brand'
                  : 'tw:border-secondary tw:hover:border-primary',
                isFocusVisible && 'tw:outline-2 tw:outline-offset-2'
              )
            }
            data-testid={`widget-style-${option.id}`}
            value={option.id}>
            {({ isSelected }) => (
              <>
                {renderIllustration(option.id, isSelected)}
                <Box align="start" gap={3}>
                  <RadioButtonBase
                    className="tw:mt-0.5"
                    isSelected={isSelected}
                    size="sm"
                  />
                  <Box direction="col" gap={1}>
                    <Typography
                      className="tw:font-semibold tw:text-primary"
                      size="text-sm">
                      {option.label}
                    </Typography>
                    <Typography className="tw:text-tertiary" size="text-sm">
                      {option.description}
                    </Typography>
                  </Box>
                </Box>
              </>
            )}
          </Radio>
          <Box align="start" className="tw:px-1" gap={2}>
            <InfoCircle className="tw:mt-0.5 tw:size-3.5 tw:shrink-0 tw:text-fg-quaternary" />
            <Typography className="tw:text-tertiary" size="text-xs">
              {option.hint}
            </Typography>
          </Box>
        </div>
      ))}
    </RadioGroup>
  );
};
