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
  Avatar,
  Box,
  Card,
  Tree,
  Typography,
} from '@openmetadata/ui-core-components';
import { Domain } from '../../../../generated/entity/domains/domain';
import { getEntityAvatarProps } from '../../../../utils/IconUtils';
import { PreviewRow } from './PersonaCustomizeApp.types';
import { SAMPLE_SUB_DOMAIN_ROWS } from './sampleData.utils';

interface PreviewListingTreeProps {
  title: string;
  rows: PreviewRow[];
  onOpen: (row: PreviewRow) => void;
}

/** Sample domains as a tree, the first one with sub-domains. */
const PreviewListingTree = ({
  title,
  rows,
  onOpen,
}: PreviewListingTreeProps) => {
  const renderItem = (row: PreviewRow, children: PreviewRow[] = []) => (
    <Tree.Item id={row.id} key={row.id} textValue={row.name}>
      <Tree.ItemContent showGuideLines hasChildItems={children.length > 0}>
        <Box align="center" gap={2}>
          <Avatar size="xs" {...getEntityAvatarProps(row.entity as Domain)} />
          <Typography size="text-sm">{row.name}</Typography>
        </Box>
      </Tree.ItemContent>
      {children.map((child) => renderItem(child))}
    </Tree.Item>
  );

  return (
    <Card.Content>
      <Tree
        aria-label={title}
        data-testid="preview-listing-tree"
        defaultExpandedKeys={rows.slice(0, 1).map(({ id }) => id)}
        onAction={(id) => {
          const row = [...rows, ...SAMPLE_SUB_DOMAIN_ROWS].find(
            (item) => item.id === id
          );
          if (row) {
            onOpen(row);
          }
        }}>
        {rows.map((row, index) =>
          renderItem(row, index === 0 ? SAMPLE_SUB_DOMAIN_ROWS : [])
        )}
      </Tree>
    </Card.Content>
  );
};

export default PreviewListingTree;
