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

import { matchModuleByPathname } from '../../platform/ai-shell/state/useActiveModule';
import { aiRegistryModule } from './aiRegistry.module';

describe('aiRegistryModule', () => {
  it('owns the registry namespace without a redundant type sub-nav', () => {
    expect(matchModuleByPathname('/ai-registry', [aiRegistryModule])).toBe(
      'ai-registry'
    );
    expect(
      matchModuleByPathname('/ai-registry/llmModel/gpt', [aiRegistryModule])
    ).toBe('ai-registry');
    expect(aiRegistryModule.subNav).toBeUndefined();
  });
});
