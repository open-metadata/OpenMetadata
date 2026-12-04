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
  UserBadge,
} from '@openmetadata/ui-core-components';
import { useTranslation } from 'react-i18next';
import { MemoryDerivation } from '../../../../generated/entity/context/memoryDerivation';
import { getShortRelativeTime } from '../../../../utils/date-time/DateTimeUtils';
import { ProposalSource } from '../../../../utils/GlossaryReview/GlossaryReview.types';
import { getConfidencePercent } from '../../../../utils/GlossaryReview/GlossaryReview.utils';
import { Transi18next } from '../../../../utils/i18next/LocalUtil';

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
      {/* One key carries the whole phrase so each locale orders status and proposer itself. */}
      <Typography
        className="tw:inline-flex tw:items-center tw:gap-2"
        color="secondary"
        size="text-xs">
        <Transi18next
          i18nKey="label.proposed-by-proposer"
          renderElement={[
            <BadgeWithDot color="warning" key="status" size="sm" type="color">
              {null}
            </BadgeWithDot>,
            // The whole cell already opens the workflow history on hover.
            <UserBadge
              data-testid={isAi ? 'proposer-agent' : 'proposer-person'}
              interactive={false}
              key="proposer"
              name={
                isAi
                  ? derivation?.evidence?.agent || t('label.ai-agent')
                  : author ?? ''
              }
              variant={isAi ? 'agent' : 'person'}
            />,
          ]}
        />
      </Typography>
      {confidence !== undefined && (
        <Typography
          className="tw:whitespace-nowrap"
          color="secondary"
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
