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
import { useNlqSearchToggle } from '../../../../hooks/useNlqSearchToggle';

/**
 * Natural-language search in the AI-mode search panel. Its queries are
 * answered by Explore's NLQ search, too expensive to run per keystroke, so the
 * panel searches nothing while it is on and Enter hands the query to Explore.
 * Scoped search (e.g. chats) has no NLQ.
 * ADR:2026-12-16-ai-mode-nlq-search-hands-off-to-explore-on-enter
 */
export const useGlobalSearchNlq = (isScoped: boolean) => {
  const { isEnabled, isActive, toggle } = useNlqSearchToggle();
  const isAvailable = isEnabled && !isScoped;

  return { isAvailable, isActive, isNlq: isAvailable && isActive, toggle };
};
