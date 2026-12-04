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
  BadgeWithDot,
  Box,
  Typography,
} from '@openmetadata/ui-core-components';
import { useTranslation } from 'react-i18next';
import { MemoryDerivation } from '../../../../generated/entity/context/memoryDerivation';
import { getShortRelativeTime } from '../../../../utils/date-time/DateTimeUtils';
import { ProposalSource } from '../../../../utils/GlossaryReview/GlossaryReview.types';
import { getConfidencePercent } from '../../../../utils/GlossaryReview/GlossaryReview.utils';
import ProposerChip from './ProposerChip';

export interface ProposalStatusBadgeProps {
  source: ProposalSource;
  /** Who proposed it, for a person's proposal. */
  author?: string;
  updatedAt?: number;
  derivation?: MemoryDerivation;
}

/** The status of a term awaiting review: who proposed it, when, and how sure an agent was. */
const ProposalStatusBadge = ({
  source,
  author,
  updatedAt,
  derivation,
}: ProposalStatusBadgeProps) => {
  const { t } = useTranslation();
  const isAi = source === 'ai';
  const confidence = getConfidencePercent(derivation);
  const relativeTime = getShortRelativeTime(updatedAt);

  return (
    <Box align="center" data-testid="proposal-status-badge" gap={2}>
      <BadgeWithDot color="warning" size="sm" type="color">
        {t('label.proposed')}
      </BadgeWithDot>
      <Typography color="secondary" size="text-xs">
        {t('label.by-lowercase')}
      </Typography>
      <ProposerChip
        name={isAi ? derivation?.evidence?.agent : author}
        source={source}
      />
      {confidence !== undefined && (
        <Typography
          className="tw:whitespace-nowrap tw:text-utility-purple-700"
          size="text-xs"
          weight="medium">
          {t('label.percent-confidence', { percent: confidence })}
        </Typography>
      )}
      {confidence !== undefined && relativeTime && (
        <Typography aria-hidden color="quaternary" size="text-xs">
          ·
        </Typography>
      )}
      {relativeTime && (
        <Typography
          className="tw:whitespace-nowrap"
          color="secondary"
          size="text-xs">
          {relativeTime}
        </Typography>
      )}
    </Box>
  );
};

export default ProposalStatusBadge;
