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
import { useTranslation } from 'react-i18next';
import { useApplicationStore } from '../../../../hooks/useApplicationStore';
import { useUserProfile } from '../../../../hooks/user-profile/useUserProfile';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { ArticleVersion, formatVersionTime } from './versions.utils';

/** Who made a version and when, for example "Marcus Hale, Dec 14, 8:59 PM". */
export const useVersionAuthor = ({
  updatedBy,
  updatedAt,
}: Pick<ArticleVersion, 'updatedAt' | 'updatedBy'>): string => {
  const { t } = useTranslation();
  const isOwn = useApplicationStore(
    ({ currentUser }) => currentUser?.name === updatedBy
  );
  const [, , user] = useUserProfile({ permission: true, name: updatedBy });
  const name = isOwn ? t('label.you') : getEntityName(user) || updatedBy;

  return `${name}, ${formatVersionTime(t, updatedAt)}`;
};
