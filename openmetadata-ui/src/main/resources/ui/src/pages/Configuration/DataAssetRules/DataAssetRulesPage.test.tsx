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
import { act, fireEvent, render, screen, within } from '@testing-library/react';
import {
  getSettingsConfigFromConfigType,
  patchEntityRule,
  patchSettingsConfig,
} from '../../../rest/settingConfigAPI';
import DataAssetRulesPage from './DataAssetRulesPage';

jest.mock('../../../rest/settingConfigAPI', () => ({
  getSettingsConfigFromConfigType: jest.fn(),
  patchEntityRule: jest.fn(),
  patchSettingsConfig: jest.fn(),
}));

jest.mock('../../../hooks/useApplicationStore', () => ({
  useApplicationStore: (select: (state: unknown) => unknown) =>
    select({ currentUser: { isAdmin: true } }),
}));

jest.mock('../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
  showSuccessToast: jest.fn(),
}));

jest.mock(
  '../../../components/common/TitleBreadcrumb/TitleBreadcrumb.component',
  () => () => <div />
);

jest.mock('../../../components/PageHeader/PageHeader.component', () => () => (
  <div />
));

jest.mock(
  '../../../components/PageLayoutV1/PageLayoutV1',
  () =>
    ({ children }: { children: React.ReactNode }) =>
      <div>{children}</div>
);

jest.mock(
  '../../../components/common/RichTextEditor/RichTextEditorPreviewNew',
  () =>
    ({ markdown }: { markdown: string }) =>
      <span>{markdown}</span>
);

describe('DataAssetRulesPage', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    (getSettingsConfigFromConfigType as jest.Mock).mockResolvedValue({
      data: {
        config_value: {
          entitySemantics: [
            {
              name: 'Single Domain',
              description: 'One domain per asset.',
              enabled: true,
              rule: '{"==":[1,1]}',
            },
            {
              name: 'Multiple Data Products are not allowed',
              description: 'One product per asset.',
              enabled: false,
              rule: '{"==":[1,1]}',
            },
            {
              name: 'A later rule',
              description: 'Existing order must remain unchanged.',
              enabled: false,
              rule: '{"==":[1,1]}',
            },
          ],
        },
      },
    });
    (patchEntityRule as jest.Mock).mockResolvedValue({});
    (patchSettingsConfig as jest.Mock).mockResolvedValue({});
  });

  it('toggling a rule patches only that rule, never the whole list', async () => {
    render(<DataAssetRulesPage />);

    const cell = await screen.findByText('Single Domain');
    const row = cell.closest('tr, [role="row"]') as HTMLElement;
    const toggle = within(row).getByRole('switch');
    await act(async () => {
      fireEvent.click(toggle);
    });

    expect(patchEntityRule).toHaveBeenCalledWith('Single Domain', [
      { op: 'replace', path: '/enabled', value: false },
    ]);
    expect(patchSettingsConfig).not.toHaveBeenCalled();
  });

  it('defaults the membership rule off and patches only its setting', async () => {
    render(<DataAssetRulesPage />);

    const related = await screen.findByText(
      'Multiple Data Products are not allowed'
    );
    const row = related.closest('tr, [role="row"]')
      ?.nextElementSibling as HTMLElement;
    const toggle = within(row).getByRole('switch', {
      name: /require.*approval/,
    });

    expect(row.nextElementSibling).toHaveTextContent('A later rule');

    expect(toggle).not.toBeChecked();

    await act(async () => {
      fireEvent.click(toggle);
    });

    expect(patchSettingsConfig).toHaveBeenCalledWith('entityRulesSettings', [
      { op: 'add', path: '/requireDataProductMembershipApproval', value: true },
    ]);
    expect(patchEntityRule).not.toHaveBeenCalled();
  });
});
