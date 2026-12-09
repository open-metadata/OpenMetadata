/*
 *  Copyright 2026 Collate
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

package org.openmetadata.service.ontology.sql;

/**
 * One statement in its two finished forms, which only {@link SqlEngineFamily#finish} writes.
 *
 * @param sql the form a person reads, with every colon written as a colon
 * @param escapedSql the form a reader of {@code :name} parameters runs, with every colon written
 *     {@code \:}
 */
public record FinishedStatement(String sql, String escapedSql) {}
