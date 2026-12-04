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
import { Avatar, Badge, Box } from '@openmetadata/ui-core-components';
import { AiAgent } from '@openmetadata/ui-core-components/icons';
import { useTranslation } from 'react-i18next';
import { ProposalSource } from '../../../../utils/GlossaryReview/GlossaryReview.types';
import { getNameInitials } from '../../../../utils/GlossaryReview/GlossaryReview.utils';

export interface ProposerChipProps {
  source: ProposalSource;
  /** The person's or the agent's display name. An agent without one is named generically. */
  name?: string;
}

/** Who proposed a term: a person's initials, or the agent icon, beside their name. */
const ProposerChip = ({ source, name }: ProposerChipProps) => {
  const { t } = useTranslation();
  const isAi = source === 'ai';
  const displayName = name || (isAi ? t('label.ai-agent') : '');

  return (
    <Badge
      color="gray"
      data-testid={isAi ? 'proposer-agent' : 'proposer-person'}
      size="sm"
      type="pill-color">
      <Box align="center" gap={1}>
        <Avatar
          alt={displayName}
          initials={isAi ? undefined : getNameInitials(displayName)}
          placeholder={
            isAi ? (
              <AiAgent
                aria-hidden
                className="tw:text-utility-purple-600"
                size={12}
              />
            ) : undefined
          }
          size="xxs"
        />
        {displayName}
      </Box>
    </Badge>
  );
};

export default ProposerChip;
