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
  TextArea,
  Typography,
  UserBadge,
} from '@openmetadata/ui-core-components';
import {
  Check,
  ChevronDown,
  ChevronUp,
} from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { EntityStatus } from '../../../../generated/entity/data/glossaryTerm';
import { getShortRelativeTime } from '../../../../utils/date-time/DateTimeUtils';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import {
  GlossaryProposal,
  ProposalDecision,
} from '../../../../utils/GlossaryReview/GlossaryReview.types';
import {
  getConfidencePercent,
  getDeciders,
  getProposalAuthor,
} from '../../../../utils/GlossaryReview/GlossaryReview.utils';
import { showErrorToast } from '../../../../utils/ToastUtils';
import ProposalEvidence from './ProposalEvidence';

/** A compact banner atop a proposed term's Overview; the agent's reasons open on demand. */
export interface ProposalCardProps {
  proposal: GlossaryProposal;
  canDecide: boolean;
  onDecide: (decision: ProposalDecision, comment?: string) => Promise<void>;
}

/** The request author's id and login, which the user card needs; nothing without both. */
const toUserReference = (ref?: { id?: string; name?: string }) =>
  ref?.id && ref.name ? { id: ref.id, name: ref.name } : undefined;

const ProposedBy = ({ proposal }: { proposal: GlossaryProposal }) => {
  const { t } = useTranslation();
  const isAi = proposal.source === 'ai';
  const confidence = isAi
    ? getConfidencePercent(proposal.derivation)
    : undefined;

  return (
    <Box align="center" className="tw:min-w-0" gap={2} wrap="wrap">
      <UserBadge
        data-testid={isAi ? 'proposer-agent' : 'proposer-person'}
        name={
          isAi
            ? proposal.derivation?.evidence?.agent || t('label.ai-agent')
            : getProposalAuthor(proposal) || t('label.unknown')
        }
        user={
          isAi ? undefined : toUserReference(proposal.approvalTask?.createdBy)
        }
        variant={isAi ? 'agent' : 'person'}
      />
      {confidence !== undefined && (
        <Badge
          color="purple"
          data-testid="proposal-confidence"
          size="sm"
          type="pill-color">
          {t('label.percent-confidence', { percent: confidence })}
        </Badge>
      )}
      <Typography
        className="tw:whitespace-nowrap"
        color="secondary"
        size="text-xs">
        {getShortRelativeTime(proposal.term.updatedAt)}
      </Typography>
    </Box>
  );
};

/** Approve or reject; rejecting first asks why, for the approval request. */
const ProposalActions = ({ onDecide }: Pick<ProposalCardProps, 'onDecide'>) => {
  const { t } = useTranslation();
  const [pendingDecision, setPendingDecision] = useState<ProposalDecision>();
  const [isAskingWhy, setIsAskingWhy] = useState(false);
  const [rejectionReason, setRejectionReason] = useState('');
  const isBusy = pendingDecision !== undefined;

  const decide = async (decision: ProposalDecision, comment?: string) => {
    setPendingDecision(decision);
    try {
      await onDecide(decision, comment);
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      setPendingDecision(undefined);
    }
  };

  if (isAskingWhy) {
    return (
      <Box className="tw:w-full" direction="col" gap={2}>
        <TextArea
          isRequired
          data-testid="proposal-rejection-reason"
          label={t('label.reason-for-rejection')}
          rows={3}
          value={rejectionReason}
          onChange={setRejectionReason}
        />
        <Box gap={2} justify="end">
          <Button
            color="secondary"
            size="sm"
            onPress={() => setIsAskingWhy(false)}>
            {t('label.cancel')}
          </Button>
          <Button
            color="primary-destructive"
            data-testid="confirm-reject-proposal"
            isDisabled={!rejectionReason.trim()}
            isLoading={pendingDecision === EntityStatus.Rejected}
            size="sm"
            onPress={() =>
              decide(EntityStatus.Rejected, rejectionReason.trim())
            }>
            {t('label.reject')}
          </Button>
        </Box>
      </Box>
    );
  }

  return (
    <Box gap={2} justify="end" wrap="wrap">
      <Button
        color="secondary-destructive"
        data-testid="reject-proposal"
        isDisabled={isBusy}
        isLoading={pendingDecision === EntityStatus.Rejected}
        size="sm"
        onPress={() => setIsAskingWhy(true)}>
        {t('label.reject')}
      </Button>
      <Button
        color="primary"
        data-testid="approve-proposal"
        iconLeading={Check}
        isDisabled={isBusy}
        isLoading={pendingDecision === EntityStatus.Approved}
        size="sm"
        onPress={() => decide(EntityStatus.Approved)}>
        {t('label.approve')}
      </Button>
    </Box>
  );
};

const DecidersNote = ({ proposal }: { proposal: GlossaryProposal }) => {
  const { t } = useTranslation();
  const deciders = getDeciders(proposal);

  return (
    <Typography color="secondary" size="text-xs">
      {deciders.length > 0
        ? t('message.waiting-on-deciders', {
            names: deciders.map((decider) => getEntityName(decider)).join(', '),
          })
        : t('message.waiting-for-approval-request')}
    </Typography>
  );
};

/** An agent's evidence stays behind its toggle; the review rule shows with it, or alone when there is none. */
const ProposalDetails = ({
  derivation,
  isAi,
  isEvidenceOpen,
}: {
  derivation?: GlossaryProposal['derivation'];
  isAi: boolean;
  isEvidenceOpen: boolean;
}) => {
  const { t } = useTranslation();

  return (
    <>
      {derivation && isEvidenceOpen && (
        <ProposalEvidence compact derivation={derivation} />
      )}
      {(!derivation || isEvidenceOpen) && (
        <Typography color="secondary" size="text-xs">
          {isAi
            ? t('message.ai-proposal-rule')
            : t('message.person-proposal-rule')}
        </Typography>
      )}
    </>
  );
};

const ProposalCard = ({ proposal, canDecide, onDecide }: ProposalCardProps) => {
  const { t } = useTranslation();
  const [isEvidenceOpen, setIsEvidenceOpen] = useState(false);
  const isAi = proposal.source === 'ai';
  const { derivation } = proposal;
  const hasEvidence = isAi && derivation;

  return (
    <Card
      aria-label={getEntityName(proposal.term)}
      color={isAi ? 'brandOutlined' : 'warning'}
      data-testid="proposal-card-expanded"
      role="region"
      size="sm">
      <Card.Content>
        <Box direction="col" gap={2}>
          <Box align="center" gap={3} justify="between" wrap="wrap">
            <Box align="center" className="tw:min-w-0" gap={2} wrap="wrap">
              <ProposedBy proposal={proposal} />
              {hasEvidence && (
                <Button
                  aria-expanded={isEvidenceOpen}
                  color="link-color"
                  data-testid="toggle-proposal-evidence"
                  iconTrailing={isEvidenceOpen ? ChevronUp : ChevronDown}
                  size="sm"
                  onPress={() => setIsEvidenceOpen((isOpen) => !isOpen)}>
                  {t('message.why-the-agent-suggested-this')}
                </Button>
              )}
            </Box>
            {canDecide ? (
              <ProposalActions onDecide={onDecide} />
            ) : (
              <DecidersNote proposal={proposal} />
            )}
          </Box>
          <ProposalDetails
            derivation={hasEvidence ? derivation : undefined}
            isAi={isAi}
            isEvidenceOpen={isEvidenceOpen}
          />
        </Box>
      </Card.Content>
    </Card>
  );
};

export default ProposalCard;
