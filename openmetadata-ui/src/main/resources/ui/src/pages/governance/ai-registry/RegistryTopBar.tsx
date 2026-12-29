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

import { Badge, Box, ButtonUtility } from '@openmetadata/ui-core-components';
import {
  Bell01,
  CpuChip01,
  HelpCircle,
} from '@openmetadata/ui-core-components/icons';
import type { PropsWithChildren } from 'react';
import { useTranslation } from 'react-i18next';
import { useLocation } from 'react-router-dom';
import { useMyTasksPath } from '../../../components/MyData/Widgets/MyTasksWidget/useMyTasksPath';
import { KNOWLEDGE_CENTER_DOC_LINK } from '../../../constants/docs.constant';
import RegistryAssetSearch from './RegistryAssetSearch';

export default function RegistryTopBar({ children }: PropsWithChildren) {
  const { t } = useTranslation();
  const inboxPath = useMyTasksPath();
  const { pathname } = useLocation();

  return (
    <Box
      align="center"
      className="tw:@container tw:relative tw:min-h-14 tw:min-w-0 tw:gap-x-1.5! tw:overflow-x-auto tw:[scrollbar-width:thin] tw:sm:gap-x-4! tw:border-b tw:border-secondary tw:bg-surface tw:px-6">
      <Box align="center" className="tw:shrink-0 tw:gap-x-2.5!">
        <span className="tw:grid tw:size-6.5 tw:shrink-0 tw:place-items-center tw:rounded-lg tw:bg-linear-to-b tw:from-utility-blue-500 tw:to-brand-solid tw:text-primary_on-brand">
          <CpuChip01 aria-hidden className="tw:size-3.5" />
        </span>
        <h1 className="tw:m-0 tw:text-md tw:font-bold tw:text-primary tw:@max-sm:max-w-min tw:@max-sm:leading-tight tw:@max-[16rem]:sr-only">
          {t('label.ai-registry')}
        </h1>
        <Badge
          className="tw:ms-1 tw:@max-sm:hidden"
          color="blue"
          size="sm"
          type="pill-color">
          {t('label.beta')}
        </Badge>
      </Box>
      <RegistryAssetSearch key={pathname} />
      <Box align="center" className="tw:shrink-0 tw:gap-2 tw:@md:gap-4">
        {children ?? (
          <>
            <ButtonUtility
              color="secondary"
              href={KNOWLEDGE_CENTER_DOC_LINK}
              icon={HelpCircle}
              size="xl"
              target="_blank"
              tooltip={t('label.documentation')}
            />
            <ButtonUtility
              color="secondary"
              href={inboxPath}
              icon={Bell01}
              size="xl"
              tooltip={t('label.inbox')}
            />
          </>
        )}
      </Box>
    </Box>
  );
}
