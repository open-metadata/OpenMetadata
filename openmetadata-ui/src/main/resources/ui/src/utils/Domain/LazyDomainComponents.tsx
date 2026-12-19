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

import { ComponentProps, lazy, Suspense } from 'react';
import Loader from '../../components/common/Loader/Loader';

const DataQualityDashboard = lazy(
  () =>
    import(
      '../../components/DataQuality/DataQualityDashboard/DataQualityDashboard.component'
    )
);

export const LazyDataQualityDashboard = (
  props: ComponentProps<typeof DataQualityDashboard>
) => (
  <Suspense
    fallback={
      <div className="tw:flex tw:h-full tw:items-center tw:justify-center tw:rounded-xl tw:bg-surface tw:p-4">
        <Loader />
      </div>
    }>
    <DataQualityDashboard {...props} />
  </Suspense>
);
