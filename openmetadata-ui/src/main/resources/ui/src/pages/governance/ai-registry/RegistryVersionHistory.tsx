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
import { useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import Loader from '../../../components/common/Loader/Loader';
import EntityVersionTimeLine from '../../../components/Entity/EntityVersionTimeLine/EntityVersionTimeLine';
import { AIRegistryEntityType } from '../../../constants/aiRegistry.constants';
import { getRegistryAssetVersions } from '../../../rest/aiRegistryAPI';

export default function RegistryVersionHistory({
  type,
  id,
  version,
  onSelect,
  onClose,
}: {
  type: AIRegistryEntityType;
  id: string;
  version: string;
  onSelect: (value: string) => void;
  onClose: () => void;
}) {
  const { t } = useTranslation();
  const history = useQuery({
    queryKey: ['ai-registry-history', type, id],
    queryFn: () => getRegistryAssetVersions(type, id),
    retry: false,
  });
  if (history.isLoading) {
    return <Loader />;
  }
  if (!history.data) {
    return (
      <Button onPress={() => void history.refetch()}>{t('label.retry')}</Button>
    );
  }

  return (
    <EntityVersionTimeLine
      currentVersion={version}
      entityType={type}
      versionHandler={onSelect}
      versionList={history.data}
      onBack={onClose}
    />
  );
}
