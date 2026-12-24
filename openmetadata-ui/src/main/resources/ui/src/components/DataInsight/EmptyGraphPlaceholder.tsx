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

import { Tooltip, Typography } from '@openmetadata/ui-core-components';
import { Database } from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import { ReactElement } from 'react';
import { useTranslation } from 'react-i18next';
import { DATA_INSIGHT_DOCS } from '../../constants/docs.constants';
import { ClientErrors } from '../../enums/Axios.enum';
import { Transi18next } from '../../utils/i18next/LocalUtil';
import NoDataPlaceholder from '../common/EmptyPlaceholder/NoDataPlaceholder';
import PermissionPlaceholder from '../common/EmptyPlaceholder/PermissionPlaceholder';

export const EmptyGraphPlaceholder = ({ icon }: { icon?: ReactElement }) => {
  const { t } = useTranslation();

  return (
    <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
      <NoDataPlaceholder
        data-testid="no-data-placeholder"
        description={t(
          'message.adding-new-entity-is-easy-just-give-it-a-spin',
          {
            entity: t('label.data-insight'),
          }
        )}
        footer={
          <Typography as="p" color="secondary" size="text-xs">
            <Tooltip title={t('label.documentation')}>
              <span>
                <Transi18next
                  i18nKey="message.refer-to-our-doc"
                  renderElement={
                    <a
                      aria-label={t('label.documentation')}
                      href={DATA_INSIGHT_DOCS}
                      rel="noreferrer"
                      target="_blank"
                    />
                  }
                  values={{
                    doc: t('label.doc-plural-lowercase'),
                  }}
                />
              </span>
            </Tooltip>
          </Typography>
        }
        icon={icon ?? <Database />}
      />
    </div>
  );
};

/**
 * Whether the API refused a chart for the caller. Charts that list individual assets or users are
 * refused (403) to a caller whose search reads are filtered, so the panel must say so rather than
 * look empty (#40585).
 */
export const isChartRefused = (error: unknown) =>
  (error as AxiosError)?.response?.status === ClientErrors.FORBIDDEN;

/** The panel for a chart the API refused for the caller, in place of "no data". */
export const RefusedGraphPlaceholder = () => {
  const { t } = useTranslation();

  return (
    <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
      <PermissionPlaceholder
        data-testid="chart-refused-placeholder"
        description={t('message.no-permission-to-view')}
      />
    </div>
  );
};
