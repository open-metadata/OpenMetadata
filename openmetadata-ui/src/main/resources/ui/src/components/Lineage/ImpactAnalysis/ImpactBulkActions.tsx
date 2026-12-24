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
  Button,
  ConfirmPopover,
  Typography,
} from '@openmetadata/ui-core-components';
import type { AxiosError } from 'axios';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import type { EntityReference } from '../../../generated/type/entityReference';
import type { TagLabel } from '../../../generated/type/tagLabel';
import { invalidateLineageQueries } from '../../../rest/queries/lineageQuery';
import { showErrorToast, showSuccessToast } from '../../../utils/ToastUtils';
import ClassificationTagPicker from '../../common/ClassificationTagPicker/ClassificationTagPicker';
import TierCard from '../../common/TierCard/TierCard';
import { UserTeamSelectableList } from '../../common/UserTeamSelectableList/UserTeamSelectableList.component';
import type { ImpactedAssetDocument } from './ImpactAnalysis.types';
import {
  addTags,
  deprecate,
  setOwners,
  setTier,
} from './ImpactBulkActions.utils';

interface ImpactBulkActionsProps {
  assets: ImpactedAssetDocument[];
  onClear: () => void;
}

/** Changes the selected assets together, each with the person's own permissions. */
const ImpactBulkActions = ({ assets, onClear }: ImpactBulkActionsProps) => {
  const { t } = useTranslation();
  const [isChanging, setIsChanging] = useState(false);

  const finish = async (change: Promise<PromiseSettledResult<unknown>[]>) => {
    setIsChanging(true);
    try {
      const results = await change;
      const failed = results.filter(({ status }) => status === 'rejected');
      if (failed.length > 0) {
        showErrorToast(
          t('message.count-of-total-failing', {
            count: failed.length,
            total: results.length,
          })
        );
      } else {
        showSuccessToast(
          t('server.update-entity-success', { entity: t('label.asset-plural') })
        );
        onClear();
      }
      await invalidateLineageQueries();
    } catch (error) {
      showErrorToast(error as AxiosError);
    }
    setIsChanging(false);
  };
  const changeEach = (
    change: (asset: ImpactedAssetDocument) => Promise<unknown>
  ) => finish(Promise.allSettled(assets.map(change)));

  return (
    <Box
      align="center"
      data-testid="impact-bulk-actions"
      direction="row"
      gap={3}
      wrap="wrap">
      <Typography size="text-sm" weight="medium">
        {t('label.n-selected-lowercase', { count: assets.length })}
      </Typography>
      <Box className="tw:w-60">
        <ClassificationTagPicker
          commitMode="staged"
          data-testid="impact-add-tags"
          placeholder={t('label.add-entity', { entity: t('label.tag-plural') })}
          onChange={(tags: TagLabel[]) =>
            tags.length > 0 && void finish(addTags(tags, assets))
          }
        />
      </Box>
      <TierCard updateTier={(tier) => changeEach(setTier(tier))}>
        <Button
          color="secondary"
          data-testid="impact-set-tier"
          isDisabled={isChanging}
          size="sm">
          {t('label.set-entity', { entity: t('label.tier') })}
        </Button>
      </TierCard>
      <UserTeamSelectableList
        hasPermission
        multiple={{ team: false, user: true }}
        onUpdate={(owners?: EntityReference[]) =>
          changeEach(setOwners(owners ?? []))
        }>
        <Button
          color="secondary"
          data-testid="impact-set-owner"
          isDisabled={isChanging}
          size="sm">
          {t('label.set-entity', { entity: t('label.owner-plural') })}
        </Button>
      </UserTeamSelectableList>
      <ConfirmPopover
        confirmText={t('label.deprecate')}
        title={t('message.are-you-sure')}
        onConfirm={() => changeEach(deprecate)}>
        <Button
          color="secondary-destructive"
          data-testid="impact-deprecate"
          isDisabled={isChanging}
          size="sm">
          {t('label.deprecate')}
        </Button>
      </ConfirmPopover>
      <Button color="link-gray" size="sm" onClick={onClear}>
        {t('label.clear')}
      </Button>
    </Box>
  );
};

export default ImpactBulkActions;
