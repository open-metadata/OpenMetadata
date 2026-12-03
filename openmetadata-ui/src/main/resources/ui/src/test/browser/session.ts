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
import { toastQueue } from '@openmetadata/ui-core-components';
import { afterEach } from 'vitest';
import { AuthProvider } from '../../generated/configuration/authenticationConfiguration';
import { useApplicationStore } from '../../hooks/useApplicationStore';

/** Toasts live in a module-level queue that outlives the unmounted page. */
export const closeToasts = () =>
  toastQueue.visibleToasts.forEach(({ key }) => toastQueue.close(key));

export const closeToastsAfterEach = () => afterEach(closeToasts);

/** A deployment whose users sign in with a password (basic auth). */
export const signInWithPassword = () =>
  useApplicationStore.setState({
    authConfig: {
      provider: AuthProvider.Basic,
      providerName: 'basic',
      scope: '',
    },
  });
