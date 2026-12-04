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
  getAvatarColorClasses,
  Typography,
} from '@openmetadata/ui-core-components';
import { AiAgent } from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';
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
  // Core Avatar has no 20px size or tinted icon placeholder, so the chip draws its own mark
  // and reuses Avatar's name-based palette for a person's initials.
  const personColors = getAvatarColorClasses(displayName);

  return (
    <span
      className="tw:inline-flex tw:items-center tw:gap-1.5 tw:whitespace-nowrap tw:rounded-full tw:border tw:border-secondary tw:bg-surface tw:py-0.5 tw:pr-2.5 tw:pl-0.5 tw:text-primary tw:shadow-xs"
      data-testid={isAi ? 'proposer-agent' : 'proposer-person'}>
      <span
        aria-hidden
        className={classNames(
          'tw:flex tw:size-5 tw:shrink-0 tw:items-center tw:justify-center tw:rounded-full tw:text-[9px] tw:font-semibold',
          isAi
            ? 'tw:bg-utility-purple-100 tw:text-utility-purple-700'
            : [personColors.container, personColors.text]
        )}>
        {isAi ? <AiAgent size={14} /> : getNameInitials(displayName)}
      </span>
      <Typography size="text-sm" weight="medium">
        {displayName}
      </Typography>
    </span>
  );
};

export default ProposerChip;
