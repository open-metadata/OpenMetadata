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

import { Box, ButtonUtility } from '@openmetadata/ui-core-components';
import {
  ClipboardCheck,
  Star01,
  StarFilled,
} from '@openmetadata/ui-core-components/icons';
import { useMutation } from '@tanstack/react-query';
import { AxiosError } from 'axios';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import { ActivityFeedTabs } from '../../../components/ActivityFeed/ActivityFeedTab/ActivityFeedTab.interface';
import Voting from '../../../components/Entity/Voting/Voting.component';
import { EntityTabs } from '../../../enums/entity.enum';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import {
  RegistryAsset,
  RegistryAssetType,
  setRegistryFollowing,
  voteOnRegistrySkill,
} from '../../../rest/aiRegistryAPI';
import { getEntityVoteStatus } from '../../../utils/EntityVoteUtils';
import { getAIRegistryDetailPath } from '../../../utils/RouterUtils';
import { showErrorToast } from '../../../utils/ToastUtils';

export default function RegistrySocialActions({
  asset,
  type,
  fqn,
  onRefresh,
}: {
  asset: RegistryAsset;
  type: RegistryAssetType;
  fqn: string;
  onRefresh: () => Promise<unknown>;
}) {
  const userId = useApplicationStore((s) => s.currentUser?.id);
  const { t } = useTranslation();
  const navigate = useNavigate();
  const followed = asset.followers?.some((ref) => ref.id === userId);
  const follow = useMutation({
    mutationFn: (id: string) =>
      setRegistryFollowing(type, asset.id, id, !followed),
    onSuccess: async () => {
      await onRefresh();
    },
    onError: (error) => showErrorToast(AxiosError.from(error)),
  });

  return (
    <Box align="center" gap={1}>
      {userId && !asset.deleted && (
        <ButtonUtility
          aria-pressed={Boolean(followed)}
          icon={followed ? StarFilled : Star01}
          isDisabled={follow.isPending}
          tooltip={t(followed ? 'label.un-follow' : 'label.follow')}
          onClick={() => follow.mutate(userId)}
        />
      )}
      {type === 'aiSkill' && userId && (
        <Voting
          disabled={asset.deleted}
          voteStatus={getEntityVoteStatus(userId, asset.votes)}
          votes={asset.votes}
          onUpdateVote={async (vote) => {
            try {
              await voteOnRegistrySkill(asset.id, vote);
              await onRefresh();
            } catch (error) {
              showErrorToast(AxiosError.from(error));
            }
          }}
        />
      )}
      <ButtonUtility
        icon={ClipboardCheck}
        tooltip={t('label.task-plural')}
        onClick={() =>
          navigate(
            `${getAIRegistryDetailPath(type, fqn)}/${
              EntityTabs.ACTIVITY_FEED
            }/${ActivityFeedTabs.TASKS}`
          )
        }
      />
    </Box>
  );
}
