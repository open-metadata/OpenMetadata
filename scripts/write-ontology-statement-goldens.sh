#!/usr/bin/env bash
#  Copyright 2026 Collate
#  Licensed under the Apache License, Version 2.0 (the "License");
#  you may not use this file except in compliance with the License.
#  You may obtain a copy of the License at
#  http://www.apache.org/licenses/LICENSE-2.0
#  Unless required by applicable law or agreed to in writing, software
#  distributed under the License is distributed on an "AS IS" BASIS,
#  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
#  See the License for the specific language governing permissions and
#  limitations under the License.

# Writes the golden SQL of the statements about ontology records, under
# openmetadata-service/src/test/resources/ontology/statements: one file for
# each engine family, mapping shape and statement.
#
# It writes only the files that do not exist yet. To write a file again,
# delete it first, run this script, and read the new text before committing it.
# OntologyStatementGoldenTest compares every statement with its file and never
# writes one.
#
# Set MVN to run another Maven launcher, such as a wrapper with its own settings.
set -euo pipefail

cd "$(dirname "$0")/.."
${MVN:-mvn} test -pl openmetadata-service \
  -Dtest=OntologyStatementGoldenWriter \
  -Dontology.statement.goldens=write \
  -Dsurefire.failIfNoSpecifiedTests=false
