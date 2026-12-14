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
/**
 * How alerts pace what they send to each target.
 */
export interface AlertDeliverySettings {
    /**
     * The most messages a second an alert sends to one target, by channel type (Slack, GChat,
     * MsTeams, Webhook, Email). A channel type without a value is not paced. Each server
     * applies the rate on its own.
     */
    messagesPerSecond?: { [key: string]: number };
}
