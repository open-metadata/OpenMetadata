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
import { LogoMonogramOmd } from '@openmetadata/ui-core-components/icons';
import { getAppModeIcons } from './AppModeSwitcher.utils';

describe('getAppModeIcons', () => {
  it('returns the OpenMetadata mark for both modes from the brand class', () => {
    expect(getAppModeIcons()).toEqual({
      classic: LogoMonogramOmd,
      ai: LogoMonogramOmd,
    });
  });

  it('falls back to the Collate marks when the swapped-in brand class has no getAppModeIcons', () => {
    jest.isolateModules(() => {
      jest.doMock('../../utils/BrandData/BrandClassBase', () => ({
        __esModule: true,
        default: {},
      }));
      const isolated: typeof import('./AppModeSwitcher.utils') =
        jest.requireActual('./AppModeSwitcher.utils');

      const icons: typeof import('@openmetadata/ui-core-components/icons') =
        jest.requireActual('@openmetadata/ui-core-components/icons');

      expect(isolated.getAppModeIcons()).toEqual({
        classic: icons.AppModeClassic,
        ai: icons.AppModeAi,
      });
    });
  });
});
