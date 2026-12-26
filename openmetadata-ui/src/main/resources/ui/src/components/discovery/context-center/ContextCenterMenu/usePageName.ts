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
import { useEffect } from 'react';
import { useTranslation } from 'react-i18next';
import { useContextCenterMenuStore } from '../../../../hooks/useContextCenterMenuStore';
import { PageHierarchy } from '../../../../interface/knowledge-center.interface';
import { getMenuPageName } from '../../../../utils/ContextCenterMenuUtils';

/** The name of a page in the menu; the open article shows its title as it is typed. */
export const usePageName = (page: PageHierarchy) => {
  const { t } = useTranslation();
  // Selected per row, so a keystroke in the title renders only the row of the open article.
  const typedTitle = useContextCenterMenuStore(({ typedTitle }) =>
    typedTitle?.fqn === page.fullyQualifiedName ? typedTitle.title : undefined
  );
  const clearTypedTitle = useContextCenterMenuStore(
    (state) => state.clearTypedTitle
  );
  // Once the menu's own data has the title, that data leads again, so a later rename shows.
  const isTypedTitleSaved =
    typedTitle !== undefined && typedTitle.trim() === page.displayName;
  useEffect(() => {
    if (isTypedTitleSaved) {
      clearTypedTitle();
    }
  }, [clearTypedTitle, isTypedTitleSaved]);

  return (
    getMenuPageName({
      ...page,
      displayName: typedTitle ?? page.displayName,
    }) || t('label.untitled')
  );
};
