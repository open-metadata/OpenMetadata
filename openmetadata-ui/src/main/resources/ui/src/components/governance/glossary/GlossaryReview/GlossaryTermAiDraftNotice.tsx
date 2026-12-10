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
import { Box } from '@openmetadata/ui-core-components';
import { useTranslation } from 'react-i18next';
import { GlossaryTerm } from '../../../../generated/entity/data/glossaryTerm';
import {
  useDecideProposal,
  useGlossaryProposal,
} from '../../../../hooks/governance/glossary/useGlossaryProposals';
import { useApplicationStore } from '../../../../hooks/useApplicationStore';
import { isAiGeneratedDraft } from '../../../../utils/GlossaryPureUtils';
import { canDecideProposal } from '../../../../utils/GlossaryReview/GlossaryReview.utils';
import { showSuccessToast } from '../../../../utils/ToastUtils';
import ProposalCard from './ProposalCard';

export interface GlossaryTermAiDraftNoticeProps {
  term: GlossaryTerm;
  isVersionView?: boolean;
  onDecided?: () => void;
}

/** An AI agent's proposal heads its term's Overview, decided there through its approval request. */
const GlossaryTermAiDraftNotice = ({
  term,
  isVersionView,
  onDecided,
}: GlossaryTermAiDraftNoticeProps) => {
  const { t } = useTranslation();
  const { currentUser } = useApplicationStore();
  const isAiProposal = !isVersionView && isAiGeneratedDraft(term);
  const proposal = useGlossaryProposal(isAiProposal ? term.id : undefined);
  const decide = useDecideProposal();

  // Until its approval request loads, the card could not say who decides the proposal.
  if (!isAiProposal || !proposal) {
    return null;
  }

  return (
    <Box
      className="tw:mb-3"
      data-testid="ai-generated-term-card"
      direction="col">
      <ProposalCard
        canDecide={!term.deleted && canDecideProposal(proposal, currentUser)}
        proposal={proposal}
        onDecide={async (decision, comment) => {
          if (await decide(proposal, decision, comment)) {
            onDecided?.();
          } else {
            showSuccessToast(t('message.vote-recorded'));
          }
        }}
      />
    </Box>
  );
};

export default GlossaryTermAiDraftNotice;
