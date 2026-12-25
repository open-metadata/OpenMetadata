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
import { FC } from 'react';
import { useContextCenterMenuTrees } from '../../../discovery/context-center/ContextCenterMenu/useContextCenterMenuTrees';
import SubPanel, { SubPanelProps } from './SubPanel';

/**
 * The Context Center menu. Articles and Documents open into trees in place, so neither page needs a
 * second navigation column. Mounted only for Context Center, so no other route loads the trees.
 */
const ContextCenterSubPanel: FC<Omit<SubPanelProps, 'itemTrees'>> = (props) => {
  const itemTrees = useContextCenterMenuTrees();

  return <SubPanel {...props} itemTrees={itemTrees} />;
};

export default ContextCenterSubPanel;
