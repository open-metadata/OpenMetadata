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
import { useQuery } from '@tanstack/react-query';
import type { ReactNode } from 'react';
import { Trans } from 'react-i18next';
import {
  dataProductQueryFn,
  dataProductQueryKey,
} from '../../../rest/queries/dataProductQuery';
import {
  getMembershipApprovalQuestionKey,
  MembershipApprovalChange,
} from '../../../utils/MembershipApprovalCopy';
import { getDataProductDetailsPath } from '../../../utils/RouterUtils';
import ContextNewTabLink from '../../common/ContextNewTabLink/ContextNewTabLink';

const ContextLink = ({ to, children }: { to?: string; children?: ReactNode }) =>
  to ? (
    <ContextNewTabLink
      className="tw:font-medium tw:text-brand-secondary"
      to={to}>
      {children}
    </ContextNewTabLink>
  ) : (
    <span>{children}</span>
  );

export const useMembershipApprovalProduct = (productFqn?: string) => {
  const { data: product } = useQuery({
    queryKey: dataProductQueryKey(productFqn ?? '', []),
    queryFn: dataProductQueryFn(productFqn ?? '', []),
    enabled: Boolean(productFqn),
    retry: false,
  });
  const path =
    productFqn && product && !product.deleted
      ? getDataProductDetailsPath(productFqn)
      : undefined;

  return { name: product?.displayName || productFqn, path };
};

const MembershipApprovalPrompt = ({
  assetPath,
  change,
  showQuestion = true,
}: {
  assetPath?: string;
  change: MembershipApprovalChange;
  showQuestion?: boolean;
}) => {
  const { name, path } = useMembershipApprovalProduct(change.product);
  const contextKey = change.isAddition
    ? 'message.membership-approval-add-context'
    : 'message.membership-approval-remove-context';

  // Keep the exact task target if the product is gone or the viewer cannot read it.
  return (
    <Trans
      components={{
        asset: <ContextLink to={assetPath} />,
        product: <ContextLink to={path} />,
      }}
      i18nKey={
        showQuestion ? getMembershipApprovalQuestionKey(change) : contextKey
      }
      values={{
        asset: change.asset,
        product: name ?? change.product,
      }}
    />
  );
};

export default MembershipApprovalPrompt;
