/*
 *  Copyright 2024 Collate.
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
  Button,
  Divider,
  Skeleton,
  Typography,
} from '@openmetadata/ui-core-components';
import { ArrowNarrowRight } from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';
import { Link } from 'react-router-dom';
import { DataStatisticWidgetProps } from '../../DataQuality.interface';
import {
  STATUS_ICON_CLASS,
  STATUS_ICON_COLOR_CLASS,
} from '../ChartWidgets.constants';

const DataStatisticWidget = ({
  className,
  countValue,
  countValueClassName,
  dataLabel,
  footer,
  icon,
  iconProps,
  isLoading,
  linkLabel,
  name,
  redirectPath,
  styleType,
  title,
  titleClassName,
}: DataStatisticWidgetProps) => {
  const Icon = icon;

  if (isLoading) {
    return <Skeleton height={200} width="100%" />;
  }

  const defaultFooter =
    redirectPath && linkLabel && !footer ? (
      <Link to={redirectPath}>
        <Button color="link-color" iconTrailing={ArrowNarrowRight} size="sm">
          {linkLabel}
        </Button>
      </Link>
    ) : null;

  const renderFooter = footer || defaultFooter;

  return (
    <div
      className={classNames(
        'data-statistic-widget-box tw:rounded-sm tw:border tw:border-secondary tw:px-4 tw:pt-4 tw:pb-2',
        className
      )}
      data-testid={`${name}-data-statistic-widget`}>
      <div className="tw:flex tw:gap-4 tw:items-center tw:mb-1">
        <div
          className={classNames(
            'data-statistic-widget-icon tw:flex tw:items-center tw:justify-center',
            styleType
              ? [
                  styleType,
                  STATUS_ICON_CLASS,
                  STATUS_ICON_COLOR_CLASS[styleType],
                ]
              : 'tw:size-10 tw:text-utility-gray-900 tw:*:size-10'
          )}>
          <Icon {...iconProps} />
        </div>
        <div className="data-statistic-widget-title">
          <Typography
            as="h4"
            className={classNames(
              'data-statistic-title-default tw:mb-1',
              titleClassName
            )}
            color="secondary"
            weight="medium">
            {title}
          </Typography>
          <Typography
            as="p"
            className={classNames(
              'data-statistic-count-default',
              countValueClassName
            )}
            data-testid="total-value"
            size="text-xl"
            weight="semibold">
            {dataLabel ? `${countValue} ${dataLabel}` : countValue}
          </Typography>
        </div>
      </div>
      {renderFooter && (
        <>
          <Divider className="data-statistic-widget-divider tw:mt-3 tw:mb-1" />
          <div className="data-statistic-widget-footer">{renderFooter}</div>
        </>
      )}
    </div>
  );
};

export default DataStatisticWidget;
