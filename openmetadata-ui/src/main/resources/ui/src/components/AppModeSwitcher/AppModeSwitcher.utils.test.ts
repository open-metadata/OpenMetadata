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
  AppModeAi,
  AppModeClassic,
  AppModeOmd,
} from '@openmetadata/ui-core-components/icons';
import brandClassBase from '../../utils/BrandData/BrandClassBase';
import { getAppModeIcons } from './AppModeSwitcher.utils';

describe('getAppModeIcons', () => {
  afterEach(() => {
    jest.restoreAllMocks();
  });

  it('returns the OpenMetadata mark for both modes from the brand class', () => {
    expect(getAppModeIcons()).toEqual({
      classic: AppModeOmd,
      ai: AppModeOmd,
    });
  });

  it('falls back to the Collate marks when a swapped-in brand class has no app-mode icons', () => {
    jest
      .spyOn(brandClassBase, 'getAppModeIcons')
      .mockReturnValue(
        undefined as unknown as ReturnType<
          typeof brandClassBase.getAppModeIcons
        >
      );

    expect(getAppModeIcons()).toEqual({
      classic: AppModeClassic,
      ai: AppModeAi,
    });
  });
});
