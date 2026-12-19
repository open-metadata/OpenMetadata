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
import { ButtonUtility, Typography } from '@openmetadata/ui-core-components';
import { Alert, XClose } from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { useLimitStore } from '../../../context/LimitsProvider/useLimitsStore';
import { getSettingsLink } from '../../../utils/SettingsModalLinkUtils';

export const LimitBanner = () => {
  const { t } = useTranslation();
  const { bannerDetails, setBannerDetails } = useLimitStore();
  const isErrored = bannerDetails?.type === 'danger';

  return (
    <header
      className={classNames(
        'pricing-banner tw:flex tw:items-center tw:justify-between tw:px-6 tw:leading-[inherit]',
        isErrored
          ? 'errored tw:bg-utility-error-200'
          : 'tw:bg-utility-warning-50'
      )}
      hidden={!bannerDetails}>
      <div className="d-flex ">
        <Alert
          className={classNames(
            'tw:self-center tw:shrink-0',
            isErrored
              ? 'tw:text-utility-error-500'
              : 'tw:text-utility-warning-400'
          )}
          size={24}
        />
        <div className="p-l-sm">
          <Typography
            as="p"
            className="pricing-header"
            size="text-sm"
            weight="semibold">
            {bannerDetails?.header}
          </Typography>
          {/* Plain <p>: Typography's prose wrapper recolours the link inside. */}
          <p className="pricing-subheader tw:text-xs tw:text-quaternary">
            {bannerDetails?.subheader} {t('message.learn-more-about')}{' '}
            <Link to={getSettingsLink('/settings/billing/plans')}>
              {t('label.plans-and-pricing')}
            </Link>
          </p>
        </div>
      </div>
      <ButtonUtility
        icon={XClose}
        size="lg"
        tooltip={t('label.close')}
        onClick={() => setBannerDetails(null)}
      />
    </header>
  );
};
