#  Copyright 2025 Collate
#  Licensed under the Collate Community License, Version 1.0 (the "License");
#  you may not use this file except in compliance with the License.
#  You may obtain a copy of the License at
#  https://github.com/open-metadata/OpenMetadata/blob/main/ingestion/LICENSE
#  Unless required by applicable law or agreed to in writing, software
#  distributed under the License is distributed on an "AS IS" BASIS,
#  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
#  See the License for the specific language governing permissions and
#  limitations under the License.

from dataclasses import dataclass, field

from lxml.etree import XMLParser, _Element, fromstring

from metadata.generated.schema.entity.data.table import Column, Constraint, DataType

SAP_LABEL = "{http://www.sap.com/Protocols/SAPData}label"
EDM_TYPES = {
    "String": DataType.STRING,
    "Boolean": DataType.BOOLEAN,
    "Byte": DataType.SMALLINT,
    "SByte": DataType.TINYINT,
    "Int16": DataType.SMALLINT,
    "Int32": DataType.INT,
    "Int64": DataType.BIGINT,
    "Decimal": DataType.DECIMAL,
    "Single": DataType.FLOAT,
    "Double": DataType.DOUBLE,
    "Date": DataType.DATE,
    "DateTime": DataType.DATETIME,
    "DateTimeOffset": DataType.TIMESTAMPZ,
    "Time": DataType.TIME,
    "TimeOfDay": DataType.TIME,
    "Guid": DataType.UUID,
    "Binary": DataType.BINARY,
}


@dataclass
class Reference:
    columns: list[str]
    target: str
    referred: list[str]


@dataclass
class EntitySet:
    name: str
    columns: list[Column]
    keys: list[str]
    label: str | None
    references: list[Reference] = field(default_factory=list)


def _column(prop: _Element, position: int) -> Column:
    edm = prop.attrib["Type"]

    def number(key: str) -> int | None:
        value = prop.get(key, "")
        return int(value) if value.isdecimal() else None

    return Column(
        name=prop.attrib["Name"],
        dataType=EDM_TYPES.get(edm.removeprefix("Edm."), DataType.UNKNOWN),
        dataTypeDisplay=edm,
        ordinalPosition=position,
        description=prop.get(SAP_LABEL),
        dataLength=number("MaxLength"),
        precision=number("Precision"),
        scale=number("Scale"),
        constraint=Constraint.NOT_NULL if prop.get("Nullable") == "false" else None,
    )


def _add_associations(root: _Element, tables: dict[str, EntitySet]) -> None:
    # Only an AssociationSet binds type-level roles to specific entity sets.
    constraints = {}
    for schema in root.iterfind(".//{*}Schema"):
        for association in schema.iterfind("{*}Association"):
            for constraint in association.iterfind("{*}ReferentialConstraint"):
                for prefix in (schema.attrib["Namespace"], schema.get("Alias")):
                    if prefix:
                        constraints[f"{prefix}.{association.attrib['Name']}"] = constraint
    for binding in root.iterfind(".//{*}AssociationSet"):
        constraint = constraints.get(binding.attrib["Association"])
        if constraint is None:
            continue
        ends = {end.attrib["Role"]: end.attrib["EntitySet"] for end in binding.iterfind("{*}End")}
        principal = constraint.find("{*}Principal")
        dependent = constraint.find("{*}Dependent")
        if principal is None or dependent is None:
            continue
        columns = [p.attrib["Name"] for p in dependent.iterfind("{*}PropertyRef")]
        referred = [p.attrib["Name"] for p in principal.iterfind("{*}PropertyRef")]
        _link(tables, ends.get(dependent.attrib["Role"]), ends.get(principal.attrib["Role"]), columns, referred)


def _link(
    tables: dict[str, EntitySet], source: str | None, target: str | None, columns: list[str], referred: list[str]
) -> None:
    # The server rejects a table whose foreign key names a column it does not have, so such keys are dropped.
    if source not in tables or target not in tables or not columns or len(columns) != len(referred):
        return
    owned = {column.name.root for column in tables[source].columns}
    available = {column.name.root for column in tables[target].columns}
    reference = Reference(columns, target, referred)
    # Two navigation properties or association sets can declare the same key.
    if owned.issuperset(columns) and available.issuperset(referred) and reference not in tables[source].references:
        tables[source].references.append(reference)


def _add_navigation_constraints(
    navigation: list[tuple[str, dict[str, str], list[_Element]]], tables: dict[str, EntitySet]
) -> None:
    # OData V4 declares a key on the dependent's navigation property; the entity set binding names the target set.
    for source, bindings, hierarchy in navigation:
        for nav in (prop for base in hierarchy for prop in base.iterfind("{*}NavigationProperty")):
            pairs = [
                (c.get("Property", ""), c.get("ReferencedProperty", ""))
                for c in nav.iterfind("{*}ReferentialConstraint")
            ]
            if not pairs or any("/" in column or not column for pair in pairs for column in pair):
                continue
            _link(tables, source, bindings.get(nav.attrib["Name"]), [c for c, _ in pairs], [r for _, r in pairs])


def _entity_hierarchy(name: str, types: dict[str, _Element]) -> list[_Element]:
    hierarchy = []
    visited = set()
    while name:
        if name in visited:
            raise ValueError(f"Cyclic OData base type {name}")
        visited.add(name)
        if name not in types:
            raise ValueError(f"Unknown OData type {name}")
        entity = types[name]
        hierarchy.append(entity)
        name = entity.get("BaseType")
    return hierarchy[::-1]


def parse_metadata(document: bytes) -> list[EntitySet]:
    root = fromstring(document, parser=XMLParser(resolve_entities=False, load_dtd=False, no_network=True))
    if root.getroottree().docinfo.doctype or not root.findall(".//{*}EntityContainer"):
        raise ValueError("Expected an OData metadata document with an entity container")
    types = {}
    for schema in root.iterfind(".//{*}Schema"):
        for entity in schema.iterfind("{*}EntityType"):
            for prefix in {schema.attrib["Namespace"], schema.get("Alias")}:
                if prefix:
                    types[f"{prefix}.{entity.attrib['Name']}"] = entity
    tables = []
    navigation = []
    for item in root.iterfind(".//{*}EntityContainer/{*}EntitySet"):
        hierarchy = _entity_hierarchy(item.attrib["EntityType"], types)
        bindings = {
            binding.attrib["Path"]: binding.attrib["Target"].rsplit("/", 1)[-1]
            for binding in item.iterfind("{*}NavigationPropertyBinding")
        }
        navigation.append((item.attrib["Name"], bindings, hierarchy))
        entity = hierarchy[-1]
        keys = [key.attrib["Name"] for base in hierarchy for key in base.iterfind("{*}Key/{*}PropertyRef")]
        properties = (prop for base in hierarchy for prop in base.iterfind("{*}Property"))
        columns = [_column(prop, i) for i, prop in enumerate(properties, 1)]
        if columns:
            tables.append(EntitySet(item.attrib["Name"], columns, keys, entity.get(SAP_LABEL)))
    by_name = {table.name: table for table in tables}
    _add_associations(root, by_name)
    _add_navigation_constraints(navigation, by_name)
    return tables
