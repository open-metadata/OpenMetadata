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

import { Button } from '@openmetadata/ui-core-components';
import { QuickLink as QuickLinkIcon } from '@openmetadata/ui-core-components/icons';
import { FC } from 'react';
import { useTranslation } from 'react-i18next';
import { QUICK_LINK_ANCHOR_PROPS } from '../../../../constants/KnowledgeCenter.constant';
import {
  KnowledgePage,
  QuickLink,
} from '../../../../interface/knowledge-center.interface';
import { getKnowledgePageName } from '../../../../utils/KnowledgePagePureUtils';
import { getSafeHttpUrl } from '../../../../utils/StringUtils';
import NoDataPlaceholder from '../../../common/EmptyPlaceholder/NoDataPlaceholder';

/** Old links can lead to a quick link, which has no text to show: only where it leads. */
const QuickLinkPage: FC<{ quickLink: KnowledgePage }> = ({ quickLink }) => {
  const { t } = useTranslation();
  const url = getSafeHttpUrl((quickLink.page as QuickLink).url);

  return (
    <div
      className="tw:relative tw:h-full tw:flex-1"
      data-testid="quick-link-page">
      <NoDataPlaceholder
        description={url}
        footer={
          url && (
            <Button
              color="secondary"
              data-testid="open-quick-link"
              href={url}
              size="sm"
              {...QUICK_LINK_ANCHOR_PROPS}>
              {t('label.open-in-new-tab')}
            </Button>
          )
        }
        icon={<QuickLinkIcon />}
        title={getKnowledgePageName(quickLink, t)}
      />
    </div>
  );
};

export default QuickLinkPage;
