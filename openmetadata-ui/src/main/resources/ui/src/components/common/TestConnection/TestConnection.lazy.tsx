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

import { Button, Skeleton } from '@openmetadata/ui-core-components';
import { lazy, Suspense } from 'react';
import { useTranslation } from 'react-i18next';
import type { TestConnectionProps } from './TestConnection.interface';

// Holds the simple test button's exact footprint (an invisible copy sized the
// same) so the toolbar does not shift when the chunk arrives.
const TestConnectionPlaceholder = () => {
  const { t } = useTranslation();

  return (
    <Skeleton variant="rounded">
      <Button isDisabled color="primary" size="sm">
        {t('label.test-entity', { entity: t('label.connection') })}
      </Button>
    </Skeleton>
  );
};

const LazyTestConnection = lazy(() => import('./TestConnection'));

const TestConnection = (props: TestConnectionProps) => (
  <Suspense fallback={<TestConnectionPlaceholder />}>
    <LazyTestConnection {...props} />
  </Suspense>
);

export default TestConnection;
