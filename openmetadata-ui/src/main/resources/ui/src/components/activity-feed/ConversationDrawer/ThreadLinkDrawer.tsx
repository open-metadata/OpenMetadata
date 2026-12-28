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

import { useIsAiMode } from '../../../hooks/useAppMode';
import ActivityThreadPanel from '../../ActivityFeed/ActivityThreadPanel/ActivityThreadPanel';
import ConversationDrawer from './ConversationDrawer';

type ThreadLinkDrawerProps = {
  threadLink: string;
  onClose: () => void;
};

/**
 * The drawer a field or entity thread icon opens: the conversation drawer in
 * AI mode, the classic tabbed panel otherwise. The classic branch goes when
 * classic mode does.
 */
const ThreadLinkDrawer = ({ threadLink, onClose }: ThreadLinkDrawerProps) =>
  useIsAiMode() ? (
    <ConversationDrawer open threadLink={threadLink} onClose={onClose} />
  ) : (
    <ActivityThreadPanel open threadLink={threadLink} onCancel={onClose} />
  );

export default ThreadLinkDrawer;
