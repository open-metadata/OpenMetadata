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

import { lazy } from 'react';
import { withSuspenseFallback } from '../../../components/AppRouter/withSuspenseFallback';
import type { SourceType } from '../../../components/SearchedData/SearchedData.interface';
import { AIRegistryEntityType } from '../../../constants/aiRegistry.constants';
import { RegistryAsset } from '../../../rest/aiRegistryAPI';
import { useRegistryEditor } from './RegistryDetailEditor';

const EntityLineageTab = withSuspenseFallback(
  lazy(() =>
    import(
      '../../../components/Lineage/EntityLineageTab/EntityLineageTab'
    ).then((module) => ({ default: module.EntityLineageTab }))
  )
);

export default function RegistryLineage({
  asset,
  type,
}: {
  asset: RegistryAsset;
  type: AIRegistryEntityType;
}) {
  const { historical, permissions } = useRegistryEditor();

  return (
    <EntityLineageTab
      deleted={Boolean(asset.deleted)}
      entity={asset as SourceType}
      entityType={type}
      hasEditAccess={!historical && permissions.canEditLineage}
    />
  );
}
