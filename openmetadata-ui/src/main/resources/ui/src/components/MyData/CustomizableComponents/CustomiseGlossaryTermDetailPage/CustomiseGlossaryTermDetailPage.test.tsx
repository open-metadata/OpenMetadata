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

import { render, screen } from '@testing-library/react';
import { Page, PageType } from '../../../../generated/system/ui/page';
import { useCustomizeStore } from '../../../../pages/CustomizablePage/CustomizeStore';
import CustomiseGlossaryTermDetailPage from './CustomiseGlossaryTermDetailPage';

jest.mock('../../../../pages/CustomizablePage/CustomizeStore', () => ({
  useCustomizeStore: jest.fn(),
}));

jest.mock('../CustomizablePageHeader/CustomizablePageHeader', () => ({
  CustomizablePageHeader: () => <div data-testid="page-header" />,
}));

jest.mock(
  '../../../Customization/CustomizeTabWidget/CustomizeTabWidget',
  () => ({
    CustomizeTabWidget: ({ isReadOnly }: { isReadOnly?: boolean }) => (
      <div data-read-only={String(isReadOnly)} data-testid="tab-widget" />
    ),
  })
);

jest.mock('../../../Glossary/GlossaryHeader/GlossaryHeaderWidget', () => ({
  GlossaryHeaderWidget: () => null,
}));

describe('CustomiseGlossaryTermDetailPage', () => {
  it.each([
    ['edit', 'false'],
    ['preview', 'true'],
  ] as const)(
    'embedded in %s, read-only is %s and its own header is not shown',
    async (embeddedMode, isReadOnly) => {
      const page = { pageType: PageType.GlossaryTerm } as Page;
      (useCustomizeStore as unknown as jest.Mock).mockReturnValue({
        currentPage: page,
        currentPageType: PageType.GlossaryTerm,
        getPage: () => page,
      });
      render(
        <CustomiseGlossaryTermDetailPage
          embeddedMode={embeddedMode}
          initialPageData={page}
          isGlossary={false}
          onSaveLayout={jest.fn()}
        />
      );

      expect(await screen.findByTestId('tab-widget')).toHaveAttribute(
        'data-read-only',
        isReadOnly
      );
      expect(screen.queryByTestId('page-header')).toBeNull();
    }
  );
});
