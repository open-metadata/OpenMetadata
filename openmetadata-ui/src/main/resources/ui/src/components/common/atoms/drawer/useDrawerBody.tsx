/*
 *  Copyright 2024 Collate.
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

import { SlideoutMenu } from '@openmetadata/ui-core-components';
import { ReactNode, useMemo } from 'react';
import Loader from '../../Loader/Loader';

export interface DrawerBodyConfig {
  children?: ReactNode;
  loading?: boolean;
  className?: string;
}

export const useDrawerBody = (config: DrawerBodyConfig = {}) => {
  const { children, loading, className } = config;

  const drawerBody = useMemo(
    () => (
      <>
        {/* Outside Content (a positioned scroll box) so the overlay covers the
            whole drawer. z-20 sits above the guide's z-10 header and footer, so
            Cancel can't be pressed while a save is in flight. */}
        {loading && (
          <div className="tw:absolute tw:inset-0 tw:z-20 tw:flex tw:items-center tw:justify-center tw:bg-primary/80">
            <Loader />
          </div>
        )}
        <SlideoutMenu.Content className={className}>
          {children}
        </SlideoutMenu.Content>
      </>
    ),
    [children, loading, className]
  );

  return {
    drawerBody,
  };
};
