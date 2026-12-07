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
import { useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { EntityType } from '../../../../../enums/entity.enum';
import { Task } from '../../../../../generated/entity/tasks/task';
import { useTermDerivations } from '../../../../../hooks/governance/glossary/useGlossaryProposals';
import ProposalEvidence from '../../../../governance/glossary/GlossaryReview/ProposalEvidence';
import { getProposingAgent } from '../taskDetail.utils';

/** An approver deciding an agent's glossary term here sees the agent's confidence and reasons too. */
const TaskAgentEvidence = ({ task }: { task: Task }) => {
  const { t } = useTranslation();
  const termId =
    task.about?.type === EntityType.GLOSSARY_TERM && getProposingAgent(task, t)
      ? task.about.id
      : undefined;
  const termIds = useMemo(() => (termId ? [termId] : []), [termId]);
  const derivation = useTermDerivations(termIds).find(
    (item) => item.entity.id === termId
  );

  return derivation ? <ProposalEvidence derivation={derivation} /> : null;
};

export default TaskAgentEvidence;
