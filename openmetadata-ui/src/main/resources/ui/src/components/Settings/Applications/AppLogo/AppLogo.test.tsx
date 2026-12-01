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
import { render, screen, waitFor } from '@testing-library/react';
import applicationsClassBase from '../AppDetails/ApplicationsClassBase';
import AppLogo from './AppLogo.component';

describe('AppLogo', () => {
  afterEach(() => {
    jest.restoreAllMocks();
  });

  it('renders the core colour icon without the grey circle for a known app', () => {
    const importSpy = jest.spyOn(applicationsClassBase, 'importAppLogo');
    jest
      .spyOn(applicationsClassBase, 'getAppColoredIcon')
      .mockReturnValue(({ className }) => (
        <svg className={className} data-testid="colored-icon" />
      ));

    const { container } = render(
      <AppLogo appName="SearchIndexingApplication" />
    );

    expect(screen.getByTestId('colored-icon')).toHaveClass('tw:size-22.5');
    expect(container.querySelector('.bg-grey-1')).toBeNull();
    expect(importSpy).not.toHaveBeenCalled();
  });

  it('falls back to the imported logo inside the grey circle for an unknown app', async () => {
    jest
      .spyOn(applicationsClassBase, 'getAppColoredIcon')
      .mockReturnValue(undefined);
    jest.spyOn(applicationsClassBase, 'importAppLogo').mockResolvedValue({
      ReactComponent: () => <svg data-testid="fallback-logo" />,
    } as unknown as Awaited<ReturnType<typeof applicationsClassBase.importAppLogo>>);

    const { container } = render(<AppLogo appName="UnknownApplication" />);

    await waitFor(() =>
      expect(screen.getByTestId('fallback-logo')).toBeInTheDocument()
    );

    expect(container.querySelector('.bg-grey-1')).not.toBeNull();
  });
});
