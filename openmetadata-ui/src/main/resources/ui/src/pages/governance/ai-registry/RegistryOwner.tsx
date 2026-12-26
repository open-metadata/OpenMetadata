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
  OwnerAvatarStack,
  toOwnerRefs,
} from '@openmetadata/ui-core-components';
import { User01 } from '@openmetadata/ui-core-components/icons';
import { useTranslation } from 'react-i18next';
import type { EntityReference } from '../../../generated/type/entityReference';

export default function RegistryOwner({
  owners,
  avatarSize = 20,
}: {
  owners?: EntityReference[];
  avatarSize?: 20 | 24;
}) {
  const { t } = useTranslation();

  return owners?.length ? (
    <OwnerAvatarStack
      avatarSize={avatarSize}
      owners={toOwnerRefs(owners)}
      variant="subtle"
    />
  ) : (
    <Box
      align="center"
      className="tw:min-w-0 tw:text-xs tw:text-tertiary"
      gap={2}>
      <span
        className={`${
          avatarSize === 24 ? 'tw:size-6' : 'tw:size-5'
        } tw:flex tw:shrink-0 tw:items-center tw:justify-center tw:rounded-full tw:border tw:border-dashed tw:border-primary tw:bg-secondary`}>
        <User01 aria-hidden className="tw:size-3 tw:text-fg-quaternary" />
      </span>
      {t('label.unassigned')}
    </Box>
  );
}
