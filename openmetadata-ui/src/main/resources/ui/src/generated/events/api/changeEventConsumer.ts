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
 * One change event consumer as operators see it: a system consumer, an alert or a consumer
 * another distribution adds. It shows how far behind the consumer is, whether a turn of it
 * is running, whether it is paused, and when and on which server its last turn ended.
 */
export interface ChangeEventConsumer {
    /**
     * The consumer's key: an alert's id, or a name such as system.auditLog.
     */
    key: string;
    /**
     * A log consumer reads change events; a timed consumer runs on an interval and makes its
     * own work. Absent when the answering server cannot build the consumer.
     */
    kind?: Kind;
    /**
     * Change events of the consumer's interest past its position, as the answering server last
     * scanned them.
     */
    lagEvents: number;
    /**
     * How long the consumer has been behind, in seconds; 0 when it is caught up.
     */
    lagSeconds: number;
    /**
     * The server that ran the consumer's last turn.
     */
    lastTurnBy?: string;
    /**
     * When the consumer's last turn ended. Absent before its first turn.
     */
    lastTurnEndedAt?: number;
    /**
     * A paused consumer is taken by no server until it is resumed.
     */
    paused: boolean;
    /**
     * The offset the consumer has handled every change event up to. Absent for a timed consumer
     * and before a log consumer's first commit.
     */
    position?: number;
    /**
     * System consumers may also use the worker kept for them.
     */
    priority: Priority;
    /**
     * False when a source of the answering server lists the consumer but the server cannot
     * build it, for example an alert naming a consumer this server does not carry: no turn of
     * it runs there.
     */
    runnable: boolean;
    /**
     * Whether a server holds a turn of the consumer now.
     */
    running: boolean;
}

/**
 * A log consumer reads change events; a timed consumer runs on an interval and makes its
 * own work. Absent when the answering server cannot build the consumer.
 */
export enum Kind {
    Log = "log",
    Timed = "timed",
}

/**
 * System consumers may also use the worker kept for them.
 */
export enum Priority {
    Standard = "standard",
    System = "system",
}
