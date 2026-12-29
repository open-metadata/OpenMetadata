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
import { renderHook } from '@testing-library/react';
import { PropsWithChildren } from 'react';
import { RouteVisibilityProvider } from '../../../../../context/RouteVisibilityProvider/RouteVisibilityProvider';
import { EntityType } from '../../../../../enums/entity.enum';
import { showErrorToast } from '../../../../../utils/ToastUtils';
import { useCustomizableListingColumns } from './useCustomizableListingColumns';

const mockTypeQuery = { customProperties: [], error: new Error('boom') };

jest.mock('../../../../../hooks/useEntityTypeCustomProperties', () => ({
  useEntityTypeCustomProperties: () => mockTypeQuery,
}));

const PROPS = {
  entityType: EntityType.DOMAIN,
  preferenceKey: 'domainList',
  entities: [],
  columns: [{ id: 'name', label: 'Name' }],
  renderCell: () => null,
};

describe('useCustomizableListingColumns', () => {
  it('reports a failed property load only while its page is on screen', () => {
    let isVisible = false;
    const { rerender } = renderHook(
      () => useCustomizableListingColumns(PROPS),
      {
        wrapper: ({ children }: PropsWithChildren) => (
          <RouteVisibilityProvider isVisible={isVisible}>
            {children}
          </RouteVisibilityProvider>
        ),
      }
    );

    expect(showErrorToast).not.toHaveBeenCalled();

    isVisible = true;
    rerender();

    expect(showErrorToast).toHaveBeenCalledTimes(1);
    expect(showErrorToast).toHaveBeenCalledWith(mockTypeQuery.error);
  });
});
