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
import { Calendar, Clock } from '@openmetadata/ui-core-components/icons';
import { useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import ActivityToolbarMenu from '../../discovery/personal-space/InboxPage/components/ActivityToolbarMenu';
import {
  DEFAULT_INBOX_DATE_PRESET,
  INBOX_DATE_RANGE_OPTIONS,
} from '../../discovery/personal-space/InboxPage/inbox.utils';

interface ActivityDateFilterProps {
  value?: string;
  onChange: (preset: string) => void;
}

/** The activity date window's preset picker, shared by both feeds. */
const ActivityDateFilter = ({ value, onChange }: ActivityDateFilterProps) => {
  const { t } = useTranslation();
  const options = useMemo(
    () =>
      Object.entries(INBOX_DATE_RANGE_OPTIONS).map(([preset, option]) => ({
        value: preset,
        label: t(option.title, option.titleData),
        // Today reads as a time, a span as dates.
        icon: option.days === 0 ? Clock : Calendar,
      })),
    [t]
  );

  return (
    <ActivityToolbarMenu
      data-testid="activity-date-filter"
      options={options}
      title={t('label.date')}
      triggerIcon={Calendar}
      value={value ?? DEFAULT_INBOX_DATE_PRESET}
      onChange={onChange}
    />
  );
};

export default ActivityDateFilter;
