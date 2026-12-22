/*
 *  Copyright 2025 Collate.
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
import type { Meta, StoryObj } from '@storybook/react-vite';
import { useState } from 'react';
import {
  PaginationButtonGroup,
  PaginationCardDefault,
  PaginationCardMinimal,
  PaginationCardWithControls,
  PaginationPageDefault,
  PaginationPageMinimalCenter,
} from '../components/application/pagination/pagination';
import { PaginationDot } from '../components/application/pagination/pagination-dot';
import {
  DEFAULT_PAGE_SIZE,
  DEFAULT_PAGE_SIZE_OPTIONS,
} from '../components/application/pagination/pagination.constants';

const meta = {
  title: 'Components/Pagination',
  component: PaginationPageDefault,
  parameters: {
    layout: 'centered',
  },
  tags: ['autodocs'],
} satisfies Meta<typeof PaginationPageDefault>;

export default meta;
type Story = StoryObj<typeof meta>;

const TOTAL_ITEMS = 100;

export const PageDefault: Story = {
  render: () => {
    const [page, setPage] = useState(1);

    return (
      <PaginationPageDefault page={page} total={10} onPageChange={setPage} />
    );
  },
};

export const PageDefaultRounded: StoryObj = {
  render: () => {
    const [page, setPage] = useState(5);

    return (
      <PaginationPageDefault
        rounded
        page={page}
        total={10}
        onPageChange={setPage}
      />
    );
  },
};

export const PageMinimalCenter: StoryObj = {
  render: () => {
    const [page, setPage] = useState(3);

    return (
      <PaginationPageMinimalCenter
        page={page}
        total={10}
        onPageChange={setPage}
      />
    );
  },
};

export const CardDefault: StoryObj = {
  render: () => {
    const [page, setPage] = useState(1);

    return (
      <div style={{ width: 600 }}>
        <PaginationCardDefault page={page} total={10} onPageChange={setPage} />
      </div>
    );
  },
};

export const CardMinimal: StoryObj = {
  render: () => {
    const [page, setPage] = useState(1);

    return (
      <div style={{ width: 600 }}>
        <PaginationCardMinimal page={page} total={10} onPageChange={setPage} />
      </div>
    );
  },
};

export const ButtonGroup: StoryObj = {
  render: () => {
    const [page, setPage] = useState(1);

    return (
      <div style={{ width: 600 }}>
        <PaginationButtonGroup page={page} total={10} onPageChange={setPage} />
      </div>
    );
  },
};

export const CardWithControls: StoryObj = {
  render: () => {
    const [page, setPage] = useState(1);
    const [pageSize, setPageSize] = useState(DEFAULT_PAGE_SIZE);
    const totalPages = Math.max(Math.ceil(TOTAL_ITEMS / pageSize), 1);

    return (
      <div style={{ width: 632 }}>
        <PaginationCardWithControls
          page={page}
          pageSize={pageSize}
          pageSizeOptions={DEFAULT_PAGE_SIZE_OPTIONS}
          total={totalPages}
          onPageChange={setPage}
          onPageSizeChange={setPageSize}
        />
      </div>
    );
  },
};

export const CardWithControlsNoPageSize: StoryObj = {
  render: () => {
    const [page, setPage] = useState(1);

    return (
      <div style={{ width: 632 }}>
        <PaginationCardWithControls
          page={page}
          total={5}
          onPageChange={setPage}
        />
      </div>
    );
  },
};

export const Dots: StoryObj = {
  render: () => {
    const [page, setPage] = useState(1);

    return (
      <div className="tw:flex tw:flex-col tw:items-center tw:gap-6">
        {(['sm', 'md', 'lg'] as const).map((size) => (
          <PaginationDot
            key={size}
            page={page}
            size={size}
            total={5}
            onPageChange={setPage}
          />
        ))}
      </div>
    );
  },
};
