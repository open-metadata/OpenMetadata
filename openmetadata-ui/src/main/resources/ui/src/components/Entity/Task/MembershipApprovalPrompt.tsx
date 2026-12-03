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
import { useTranslation } from 'react-i18next';
import {
  dataProductQueryFn,
  dataProductQueryKey,
} from '../../../rest/queries/dataProductQuery';
import {
  getMembershipApprovalQuestion,
  MembershipApprovalChange,
} from '../../../utils/MembershipApprovalCopy';

const MembershipApprovalPrompt = ({
  change,
}: {
  change: MembershipApprovalChange;
}) => {
  const { t } = useTranslation();
  const { data: product } = useQuery({
    queryKey: dataProductQueryKey(change.product, []),
    queryFn: dataProductQueryFn(change.product, []),
    retry: false,
  });

  // Keep the exact task target if the product is gone or the viewer cannot read it.
  return (
    <>
      {getMembershipApprovalQuestion(
        change,
        t,
        product?.displayName || change.product
      )}
    </>
  );
};

export default MembershipApprovalPrompt;
