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
  ProgressBarBase,
  Typography,
} from '@openmetadata/ui-core-components';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { MemoryDerivation } from '../../../../generated/entity/context/memoryDerivation';
import contextCenterClassBase from '../../../../utils/ContextCenterClassBase';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { getConfidencePercent } from '../../../../utils/GlossaryReview/GlossaryReview.utils';

export interface ProposalEvidenceProps {
  derivation: MemoryDerivation;
  /** Reasons only, under a toggle that already names them beside the agent and its confidence. */
  compact?: boolean;
}

/** Why an AI agent proposed a term: its confidence, its reasons and the memory it read. */
const ProposalEvidence = ({
  derivation,
  compact = false,
}: ProposalEvidenceProps) => {
  const { t } = useTranslation();
  const confidence = getConfidencePercent(derivation);

  return (
    <div
      className="tw:rounded-lg tw:border tw:border-utility-purple-100 tw:bg-utility-purple-50 tw:px-3 tw:py-2.5"
      data-testid="proposal-evidence">
      <Box direction="col" gap={2}>
        {!compact && confidence !== undefined && (
          <Box align="center" gap={2} wrap="wrap">
            <Typography
              className="tw:shrink-0"
              color="secondary"
              size="text-xs">
              {t('label.confidence')}
            </Typography>
            <ProgressBarBase
              aria-label={t('label.confidence')}
              className="tw:min-w-8 tw:flex-1"
              color="var(--tw-color-utility-purple-500)"
              value={confidence}
            />
            <span className="tw:text-xs tw:font-semibold tw:text-utility-purple-700">
              {`${confidence}%`}
            </span>
          </Box>
        )}
        {!compact && (
          <Typography color="secondary" size="text-xs" weight="semibold">
            {t('message.why-the-agent-suggested-this')}
          </Typography>
        )}
        <ul className="tw:m-0 tw:list-disc tw:pl-4 tw:text-xs tw:break-words tw:text-secondary tw:marker:text-utility-purple-500">
          {(derivation.evidence?.reasons ?? []).map((reason) => (
            <li key={reason}>{reason}</li>
          ))}
          <li>
            {t('message.derived-from-memory')}{' '}
            <Link
              data-testid="proposal-source-memory"
              to={`${contextCenterClassBase.getMemoriesListPath()}?memory=${encodeURIComponent(
                derivation.memory.name ?? ''
              )}`}>
              {getEntityName(derivation.memory)}
            </Link>
          </li>
        </ul>
      </Box>
    </div>
  );
};

export default ProposalEvidence;
