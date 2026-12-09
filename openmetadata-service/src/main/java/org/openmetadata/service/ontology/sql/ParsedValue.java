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

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.UUID;

/**
 * A value in the Java type its column's data type calls for. An engine family writes each variant
 * from this parsed form, never from the text the value arrived as, and a driver binds it as it is.
 */
public sealed interface ParsedValue {
  record WholeNumber(BigInteger value) implements ParsedValue {}

  record DecimalNumber(BigDecimal value) implements ParsedValue {}

  record Text(String value) implements ParsedValue {}

  record Bool(boolean value) implements ParsedValue {}

  record CalendarDate(LocalDate value) implements ParsedValue {}

  record TimeOfDay(LocalTime value) implements ParsedValue {}

  /** A date and a time of day with no offset. */
  record Timestamp(LocalDateTime value) implements ParsedValue {}

  record Uuid(UUID value) implements ParsedValue {}
}
