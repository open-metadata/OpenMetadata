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
import { useTranslation } from 'react-i18next';
import type { MembershipApprovalChange } from '../../../utils/MembershipApprovalCopy';
import ContextNewTabLink from '../../common/ContextNewTabLink/ContextNewTabLink';
import { useMembershipApprovalProduct } from './MembershipApprovalPrompt';

const MembershipApprovalSummary = ({
  change,
}: {
  change: MembershipApprovalChange;
}) => {
  const { t } = useTranslation();
  const product = useMembershipApprovalProduct(change.product);
  const productName = product.name ?? change.product;

  return (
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
        {product.path ? (
          <ContextNewTabLink to={product.path}>{productName}</ContextNewTabLink>
        ) : (
          productName
        )}
      </Typography>
    </Box>
  );
};

export default MembershipApprovalSummary;
