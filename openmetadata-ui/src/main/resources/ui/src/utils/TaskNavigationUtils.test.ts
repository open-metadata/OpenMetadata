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
import { getEntityTasksPath, resolveTaskLink } from './TaskNavigationUtils';

describe('task links about a user', () => {
  afterEach(() => {
    useAppModeStore.getState().setMode(DEFAULT_APP_MODE);
    globalThis.history.replaceState(null, '', '/');
  });

  it.each([DEFAULT_APP_MODE, AI_APP_MODE])(
    'builds the classic user tasks path in %s mode',
    (mode) => {
      useAppModeStore.getState().setMode(mode);

      expect(getEntityTasksPath(EntityType.USER, 'alice')).toBe(
        '/users/alice/activity_feed/tasks'
      );
    }
  );

  it('keeps the classic user tasks path as the link in classic mode', () => {
    expect(resolveTaskLink('/users/alice/activity_feed/tasks')).toBe(
      '/users/alice/activity_feed/tasks'
    );
  });

  it('resolves a user task link to the settings modal in AI mode', () => {
    useAppModeStore.getState().setMode(AI_APP_MODE);
    globalThis.history.replaceState(null, '', '/inbox?a=1');

    expect(resolveTaskLink('/users/alice/activity_feed/tasks')).toBe(
      '?a=1#members/user/alice/tasks'
    );
  });

  it.each(['/table/svc.db.schema.orders/activity_feed/tasks', ''])(
    'leaves %p unchanged in AI mode',
    (path) => {
      useAppModeStore.getState().setMode(AI_APP_MODE);

      expect(resolveTaskLink(path)).toBe(path);
    }
  );
});
