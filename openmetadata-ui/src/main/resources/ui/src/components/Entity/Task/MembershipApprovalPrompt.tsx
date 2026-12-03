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
import { Link } from 'react-router-dom';
import {
  dataProductQueryFn,
  dataProductQueryKey,
} from '../../../rest/queries/dataProductQuery';
import {
  getMembershipApprovalQuestionKey,
  MembershipApprovalChange,
} from '../../../utils/MembershipApprovalCopy';
import { getDataProductDetailsPath } from '../../../utils/RouterUtils';

const ContextLink = ({ to, children }: { to?: string; children?: ReactNode }) =>
  to ? (
    <Link className="tw:font-medium tw:text-brand-secondary" to={to}>
      {children}
    </Link>
  ) : (
    <span>{children}</span>
  );

const MembershipApprovalPrompt = ({
  assetPath,
  change,
}: {
  assetPath?: string;
  change: MembershipApprovalChange;
}) => {
  const { data: product } = useQuery({
    queryKey: dataProductQueryKey(change.product, []),
    queryFn: dataProductQueryFn(change.product, []),
    retry: false,
  });
  const productPath =
    product && !product.deleted
      ? getDataProductDetailsPath(change.product)
      : undefined;

  // Keep the exact task target if the product is gone or the viewer cannot read it.
  return (
    <Trans
      components={{
        asset: <ContextLink to={assetPath} />,
        product: <ContextLink to={productPath} />,
      }}
      i18nKey={getMembershipApprovalQuestionKey(change)}
      values={{
        asset: change.asset,
        product: product?.displayName || change.product,
      }}
    />
  );
};

export default MembershipApprovalPrompt;
