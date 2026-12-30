/*
 *  Copyright 2025 Collate.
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

import { Button, Typography } from '@openmetadata/ui-core-components';
import { ArrowUpRight } from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';
import React, { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { AuthProvider } from '../../../generated/settings/settings';
import { PROVIDER_OPTIONS } from '../../../utils/SSOUtils';
import SsoProviderIcon from '../SsoProviderIcon/SsoProviderIcon';
import { ProviderSelectorProps } from './ProviderSelector.interface';

const ProviderSelector: React.FC<ProviderSelectorProps> = ({
  selectedProvider: initialSelectedProvider,
  onProviderSelect,
}) => {
  const { t } = useTranslation();
  const [selectedProvider, setSelectedProvider] = useState<
    AuthProvider | undefined
  >(initialSelectedProvider);

  const handleCardClick = (provider: AuthProvider) => {
    setSelectedProvider(provider);
  };

  const handleConfigureClick = () => {
    if (selectedProvider) {
      onProviderSelect(selectedProvider);
    }
  };

  return (
    <div className="provider-selector-container">
      <div className="provider-selector-header tw:mb-6 tw:flex tw:items-center tw:justify-between">
        <Typography
          as="h5"
          className="not-prose tw:m-0 tw:leading-6 tw:text-secondary"
          size="text-lg"
          weight="semibold">
          {t('label.choose-provider')}
        </Typography>
        <Button
          color="primary"
          iconTrailing={ArrowUpRight}
          isDisabled={!selectedProvider}
          onClick={handleConfigureClick}>
          {t('label.configure')}
        </Button>
      </div>

      <div className="provider-selection-container d-flex flex-wrap tw:gap-6">
        {PROVIDER_OPTIONS.map((provider) => (
          <div
            className={classNames(
              'provider-item tw:flex tw:w-85 tw:cursor-pointer tw:items-center tw:gap-5 tw:rounded-xl tw:border tw:border-secondary tw:bg-surface tw:px-5 tw:py-3 tw:shadow-xs',
              'tw:outline-offset-4 tw:outline-utility-brand-600 tw:hover:outline-2',
              { 'selected tw:outline-2': selectedProvider === provider.key }
            )}
            key={provider.key}
            role="button"
            tabIndex={0}
            onClick={() => handleCardClick(provider.key)}
            onKeyDown={(e) => {
              if (e.key === 'Enter' || e.key === ' ') {
                handleCardClick(provider.key);
              }
            }}>
            <div className="provider-icon tw:flex tw:size-14 tw:shrink-0 tw:items-center tw:justify-center tw:rounded-2xl tw:border tw:border-primary tw:bg-surface">
              <div className="provider-icon-inner tw:flex tw:size-12 tw:items-center tw:justify-center tw:rounded-xl tw:border tw:border-primary tw:bg-surface tw:shadow-lg">
                <SsoProviderIcon alt={provider.label} icon={provider.icon} />
              </div>
            </div>
            <Typography
              className="provider-name tw:whitespace-nowrap tw:text-center tw:text-primary"
              size="text-md"
              weight="semibold">
              {provider.label}
            </Typography>
          </div>
        ))}
      </div>
    </div>
  );
};

export default ProviderSelector;
