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

import java.util.List;

/**
 * The form of a statement that a driver binds.
 *
 * @param text the statement with a named parameter where each value goes: {@code :p0}, {@code :p1}
 *     and so on. Every other colon is written {@code \:}, so no name in the text reads as a
 *     parameter
 * @param parameters the value of each parameter, in the order the text names them
 */
public record BoundStatement(String text, List<TypedValue> parameters) {}
