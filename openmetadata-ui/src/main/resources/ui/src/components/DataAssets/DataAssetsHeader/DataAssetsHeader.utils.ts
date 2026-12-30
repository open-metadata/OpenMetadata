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
import {
  LifecycleRequests,
  NO_LIFECYCLE_REQUESTS,
} from '../../../hooks/useLifecycleRequests';
import { DataAssetsHeaderProps } from './DataAssetsHeader.interface';

/** The asset's lifecycle status, for the asset types that carry one. */
export const lifecycleStatusOf = (
  dataAsset: DataAssetsHeaderProps['dataAsset']
) => ('entityStatus' in dataAsset ? dataAsset.entityStatus : undefined);

export const lifecycleRequestsOrNone = (requests?: LifecycleRequests) =>
  requests ?? NO_LIFECYCLE_REQUESTS;

export const listOrEmpty = <T>(items?: ReadonlyArray<T>) => items ?? [];
