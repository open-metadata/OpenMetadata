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
import { useForm } from 'react-hook-form';
import { expect } from 'storybook/test';
import { Badge } from '../components/base/badges/badges';
import { getField } from '../components/application/form-field/form-field';
import { FieldTypes } from '../components/application/form-field/form-field.types';
import { HookForm } from '../components/base/form/hook-form';

const Demo = ({ label }: { label: string }) => {
  const form = useForm({ defaultValues: { owner: '' } });

  return (
    <div style={{ width: 320 }}>
      <HookForm form={form}>
        {getField({
          id: 'owner',
          name: 'owner',
          label: (
            <>
              {label} <Badge size="sm">String</Badge>
            </>
          ),
          placeholder: 'Enter a value',
          type: FieldTypes.TEXT,
        })}
      </HookForm>
    </div>
  );
};

const meta = {
  component: Demo,
  parameters: { layout: 'centered' },
} satisfies Meta<typeof Demo>;

export default meta;
type Story = StoryObj<typeof meta>;

/** A label that is not plain text still names the field: the field points `aria-labelledby` at it. */
export const RichLabel: Story = {
  args: { label: 'Owner' },
  play: async ({ canvas }) => {
    await expect(
      canvas.getByRole('textbox', { name: 'Owner String' })
    ).toBeInTheDocument();
  },
};
