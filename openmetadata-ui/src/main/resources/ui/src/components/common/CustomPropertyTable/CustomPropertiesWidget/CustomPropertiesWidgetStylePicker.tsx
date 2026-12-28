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
import { WidgetStylePicker } from '../../WidgetSettings/WidgetStylePicker';
import {
  CUSTOM_PROPERTIES_WIDGET_STYLES,
  CUSTOM_PROPERTIES_WIDGET_STYLE_LABEL,
} from './CustomPropertiesWidget.constants';
import { CustomPropertiesWidgetStyle } from './CustomPropertiesWidget.interface';
import { CustomPropertiesWidgetStylePickerProps } from './CustomPropertiesWidgetStylePicker.interface';

const STYLE_TEXT_KEYS: Record<
  CustomPropertiesWidgetStyle,
  { description: string; hint: string }
> = {
  preview: {
    description: 'message.custom-properties-preview-style-description',
    hint: 'message.custom-properties-preview-style-hint',
  },
  fullWidth: {
    description: 'message.custom-properties-full-width-style-description',
    hint: 'message.custom-properties-full-width-style-hint',
  },
};

const SKELETON_BAR = 'tw:h-2.5 tw:rounded-sm tw:bg-quaternary';

/** Thumbnail of the tab with the widget in place: side list or full section. */
const StyleIllustration = ({
  style,
  isSelected,
}: {
  style: CustomPropertiesWidgetStyle;
  isSelected: boolean;
}) => {
  const widgetClass = classNames(
    'tw:rounded-md tw:border tw:bg-primary',
    isSelected ? 'tw:border-brand' : 'tw:border-secondary'
  );

  return (
    <div
      aria-hidden
      className={classNames(
        'tw:flex tw:h-22 tw:gap-2 tw:rounded-lg tw:p-3',
        isSelected ? 'tw:bg-brand-primary' : 'tw:bg-secondary'
      )}>
      {style === 'preview' ? (
        <>
          <div className="tw:flex-1 tw:rounded-md tw:border tw:border-secondary tw:bg-primary" />
          <div
            className={classNames(
              widgetClass,
              'tw:flex tw:w-11 tw:flex-col tw:gap-1.5 tw:p-1.5'
            )}>
            {[0, 1, 2, 3, 4].map((line) => (
              <span
                className="tw:h-1 tw:rounded-sm tw:bg-quaternary"
                key={line}
              />
            ))}
          </div>
        </>
      ) : (
        <div
          className={classNames(
            widgetClass,
            'tw:flex tw:flex-1 tw:flex-col tw:gap-1.5 tw:p-2'
          )}>
          <span
            className={classNames(
              'tw:h-1 tw:w-1/3 tw:rounded-sm',
              isSelected ? 'tw:bg-brand-solid' : 'tw:bg-quaternary'
            )}
          />
          <div className="tw:flex tw:gap-1.5">
            <span className={classNames(SKELETON_BAR, 'tw:flex-1')} />
            <span className={classNames(SKELETON_BAR, 'tw:flex-1')} />
          </div>
          <span className={SKELETON_BAR} />
        </div>
      )}
    </div>
  );
};

export const CustomPropertiesWidgetStylePicker = ({
  value,
  onChange,
}: CustomPropertiesWidgetStylePickerProps) => {
  const { t } = useTranslation();

  return (
    <WidgetStylePicker
      options={CUSTOM_PROPERTIES_WIDGET_STYLES.map((style) => ({
        id: style,
        label: t(CUSTOM_PROPERTIES_WIDGET_STYLE_LABEL[style]),
        description: t(STYLE_TEXT_KEYS[style].description),
        hint: t(STYLE_TEXT_KEYS[style].hint),
      }))}
      renderIllustration={(style, isSelected) => (
        <StyleIllustration isSelected={isSelected} style={style} />
      )}
      value={value}
      onChange={onChange}
    />
  );
};
