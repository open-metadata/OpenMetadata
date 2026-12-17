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

import { AI_APP_MODE, DEFAULT_APP_MODE } from '../constants/appMode.constants';
import { EntityType } from '../enums/entity.enum';
import { useAppModeStore } from '../hooks/useAppMode';
import { getEntityTasksPath } from './TaskNavigationUtils';

describe('getEntityTasksPath for a task about a user', () => {
  afterEach(() => {
    useAppModeStore.getState().setMode(DEFAULT_APP_MODE);
    globalThis.history.replaceState(null, '', '/');
  });

  it('opens the classic user page tasks tab in classic mode', () => {
    expect(getEntityTasksPath(EntityType.USER, 'alice')).toBe(
      '/users/alice/activity_feed/tasks'
    );
  });

  it('opens the settings modal user detail on Tasks in AI mode', () => {
    useAppModeStore.getState().setMode(AI_APP_MODE);
    globalThis.history.replaceState(null, '', '/inbox?a=1');

    expect(getEntityTasksPath(EntityType.USER, 'alice')).toBe(
      '?a=1#members/user/alice/tasks'
    );
  });
});
