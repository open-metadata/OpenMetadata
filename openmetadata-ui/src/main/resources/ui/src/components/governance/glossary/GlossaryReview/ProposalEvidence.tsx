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
  Badge,
  Box,
  Button,
  Card,
  Dot,
  ProgressBarBase,
  Typography,
} from '@openmetadata/ui-core-components';
import { uniq } from 'lodash';
import { useTranslation } from 'react-i18next';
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
    <Card data-testid="proposal-evidence" size="sm" variant="muted">
      <Card.Content>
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
              <Badge color="purple" size="sm" type="pill-color">
                {`${confidence}%`}
              </Badge>
            </Box>
          )}
          {!compact && (
            <Typography color="secondary" size="text-xs" weight="semibold">
              {t('message.why-the-agent-suggested-this')}
            </Typography>
          )}
          <Box direction="col" gap={1} role="list">
            {uniq(derivation.evidence?.reasons ?? []).map((reason) => (
              <Box align="start" gap={2} key={reason} role="listitem">
                <Dot
                  className="tw:mt-1.5 tw:shrink-0 tw:text-utility-purple-500"
                  size="sm"
                />
                <Typography
                  className="tw:break-words"
                  color="secondary"
                  size="text-xs">
                  {reason}
                </Typography>
              </Box>
            ))}
            <Box align="center" gap={2} role="listitem" wrap="wrap">
              <Dot
                className="tw:shrink-0 tw:text-utility-purple-500"
                size="sm"
              />
              <Typography color="secondary" size="text-xs">
                {t('message.derived-from-memory')}
              </Typography>
              <Button
                color="link-color"
                data-testid="proposal-source-memory"
                href={`${contextCenterClassBase.getMemoriesListPath()}?memory=${encodeURIComponent(
                  derivation.memory.name ?? ''
                )}`}
                size="xs">
                {getEntityName(derivation.memory)}
              </Button>
            </Box>
          </Box>
        </Box>
      </Card.Content>
    </Card>
  );
};

export default ProposalEvidence;
