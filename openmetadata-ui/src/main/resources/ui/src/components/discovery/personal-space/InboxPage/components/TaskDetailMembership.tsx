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

import { Box, Typography } from '@openmetadata/ui-core-components';
import type { ReactNode } from 'react';
import { Trans, useTranslation } from 'react-i18next';
import type { MembershipApprovalChange } from '../../../../../utils/MembershipApprovalCopy';
import ContextNewTabLink from '../../../../common/ContextNewTabLink/ContextNewTabLink';
import { useMembershipApprovalProduct } from '../../../../Entity/Task/MembershipApprovalPrompt';

// Match only the workflow's exact generated description (CreateTask.java).
// Preserve other text, including user-added explanations after that prefix.
export const isDefaultMembershipContext = (
  description?: string,
  assetName?: string
): boolean =>
  Boolean(assetName && description === `Approval required for ${assetName}`);

const ProductReference = ({
  path,
  children,
}: {
  path?: string;
  children?: ReactNode;
}) =>
  path ? (
    <ContextNewTabLink to={path}>{children}</ContextNewTabLink>
  ) : (
    <span>{children}</span>
  );

const TaskDetailMembership = ({
  assetPath,
  change,
  isAssignedToDecide,
  showContext,
}: {
  assetPath: string;
  change: MembershipApprovalChange;
  isAssignedToDecide: boolean;
  showContext: boolean;
}) => {
  const { t } = useTranslation();
  const product = useMembershipApprovalProduct(change.product);
  const productName = product.name ?? change.product;

  return (
    <Box direction="col" gap={3}>
      <Box
        className="tw:rounded-xl tw:border tw:border-secondary tw:px-4 tw:py-3"
        data-testid="task-membership-change"
        direction="col"
        gap={1}>
        <Typography size="text-sm" weight="semibold">
          {t('message.membership-approval-proposed-change')}
        </Typography>
        <Typography size="text-sm">
          {t(
            change.isAddition
              ? 'message.membership-approval-add-to-product'
              : 'message.membership-approval-remove-from-product'
          )}
          {': '}
          <ProductReference path={product.path}>{productName}</ProductReference>
        </Typography>
      </Box>
      {showContext && (
        <Typography data-testid="task-membership-context" size="text-sm">
          <Trans
            components={{
              asset: <ContextNewTabLink to={assetPath} />,
              product: <ProductReference path={product.path} />,
            }}
            i18nKey={
              change.isAddition
                ? 'message.membership-approval-add-context'
                : 'message.membership-approval-remove-context'
            }
            values={{ asset: change.asset, product: productName }}
          />
        </Typography>
      )}
      {isAssignedToDecide && (
        <Typography className="tw:text-tertiary" size="text-sm">
          {t('message.membership-approval-assigned-to-you')}
        </Typography>
      )}
    </Box>
  );
};

export default TaskDetailMembership;
