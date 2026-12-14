#  Copyright 2026 Collate
#  Licensed under the Collate Community License, Version 1.0 (the "License");
#  you may not use this file except in compliance with the License.
#  You may obtain a copy of the License at
#  https://github.com/open-metadata/OpenMetadata/blob/main/ingestion/LICENSE
#  Unless required by applicable law or agreed to in writing, software
#  distributed under the License is distributed on an "AS IS" BASIS,
#  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
#  See the License for the specific language governing permissions and
#  limitations under the License.
"""Pure transformations for curated Purview metadata."""

import hashlib
import json
import re
from collections import Counter
from collections.abc import Iterable
from dataclasses import dataclass
from datetime import datetime, timezone
from html.parser import HTMLParser
from typing import Any

from metadata.generated.schema.type.entityReference import EntityReference
from metadata.generated.schema.type.tagLabel import LabelType, State, TagFQN, TagLabel, TagSource
from metadata.ingestion.source.metadata.purview.models import ClassicEntity, ClassicTerm, ManagedAttribute
from metadata.utils import fqn

BLOCK_TAGS = {"p", "div", "section", "article"}
HEADING_TAGS = {"h1", "h2", "h3", "h4", "h5", "h6"}
# Unified Catalog statuses are upper case (DRAFT, PUBLISHED, EXPIRED); classic glossary term statuses are
# title case (Draft, Approved, Alert, Expired). Alert means a steward flagged the term for attention.
STATUS_MAP = {
    "DRAFT": "Draft",
    "PUBLISHED": "Approved",
    "APPROVED": "Approved",
    "EXPIRED": "Deprecated",
    "ALERT": "In Review",
}
# Purview data product types onto the ODPS taxonomy OpenMetadata uses. Types without an honest match
# are left unset; the raw Purview value is always kept in a custom property.
DATA_PRODUCT_TYPE_MAP = {
    "DashboardsOrReports": "REPORTS",
    "Analytical": "ANALYTIC_VIEW",
    "AnalyticsModel": "ANALYTIC_VIEW",
    "SemanticModel": "ANALYTIC_VIEW",
    "AI": "ALGORITHM",
    "ModelTypes": "ALGORITHM",
    "Master": "DATASET",
    "Reference": "DATASET",
    "MasterDataAndReferenceData": "DATASET",
    "TransactionalDataset": "DATASET",
    "Operational": "DATASET",
    "MLAITrainingDataSet": "DATASET",
    "MLAITestingDataSet": "DATASET",
}
# Classic (Atlas) glossary relation arrays onto relation types OpenMetadata seeds. Purview kinds
# with no seeded equivalent (preferred, replacement, valid-value and translated terms) stay relatedTo.
CLASSIC_RELATION_TYPES = (
    ("related_terms", "relatedTo"),
    ("see_also", "seeAlso"),
    ("antonyms", "antonym"),
    ("synonyms", "synonym"),
    ("is_a", "subClassOf"),
    ("classifies", "superClassOf"),
    ("preferred_terms", "relatedTo"),
    ("replacement_terms", "relatedTo"),
    ("valid_values", "relatedTo"),
    ("translated_terms", "relatedTo"),
)


# Deeper markup is kept as text of the element at this depth, so rendering stays within Python's recursion limit
MAX_RICH_TEXT_NESTING = 100

# Elements that never hold content: the parser closes them at once, as browsers do.
VOID_TAGS = frozenset(
    {
        "area",
        "base",
        "basefont",
        "bgsound",
        "br",
        "col",
        "command",
        "embed",
        "frame",
        "hr",
        "image",
        "img",
        "input",
        "isindex",
        "keygen",
        "link",
        "menuitem",
        "meta",
        "nextid",
        "param",
        "source",
        "spacer",
        "track",
        "wbr",
    }
)


@dataclass
class _Element:
    """One HTML element of a Purview rich-text description; text children are plain strings."""

    name: str
    attrs: dict[str, str]
    children: "list[_Element | str]"


class _RichTextParser(HTMLParser):
    """Builds an element tree from rich text with the standard library parser.

    Purview rich text is small, trusted-shape HTML, so the tree follows the markup literally: an end tag
    closes the nearest open element of its name and anything opened inside it, a stray end tag is ignored,
    and comments, declarations and processing instructions are dropped.
    """

    def __init__(self) -> None:
        super().__init__(convert_charrefs=True)
        self.root = _Element(name="", attrs={}, children=[])
        self._open: list[_Element] = [self.root]
        # Elements opened past MAX_RICH_TEXT_NESTING, by tag: their content joins the deepest element kept
        self._flattened: Counter[str] = Counter()

    def handle_starttag(self, tag: str, attrs: list[tuple[str, str | None]]) -> None:
        if tag not in VOID_TAGS and len(self._open) > MAX_RICH_TEXT_NESTING:
            self._flattened[tag] += 1
            return
        element = _Element(name=tag, attrs={key: value or "" for key, value in attrs}, children=[])
        self._open[-1].children.append(element)
        if tag not in VOID_TAGS:
            self._open.append(element)

    def handle_endtag(self, tag: str) -> None:
        if self._flattened[tag]:
            self._flattened[tag] -= 1
            return
        for index in range(len(self._open) - 1, 0, -1):
            if self._open[index].name == tag:
                del self._open[index:]
                return

    def handle_data(self, data: str) -> None:
        children = self._open[-1].children
        if children and isinstance(children[-1], str):
            children[-1] += data
        else:
            children.append(data)


def rich_text_to_markdown(value: str | None) -> str | None:
    if not value or not value.strip():
        return None
    parser = _RichTextParser()
    parser.feed(value)
    parser.close()
    rendered = "".join(_render_node(node, 0) for node in parser.root.children)
    return re.sub(r"\n{3,}", "\n\n", rendered).strip() or None


def _child_elements(node: _Element, names: set[str]) -> list[_Element]:
    return [child for child in node.children if isinstance(child, _Element) and child.name in names]


def _render_children(node: _Element, depth: int) -> str:
    return "".join(_render_node(child, depth) for child in node.children)


def _render_node(node: "_Element | str", depth: int) -> str:
    if isinstance(node, str):
        # Text such as "&lt;img&gt;" was decoded by the parser; keep it text rather than markup.
        return re.sub(r"\s+", " ", node).replace("<", "&lt;").replace(">", "&gt;")
    if node.name in {"script", "style"}:
        return ""
    if node.name == "br":
        return "  \n"
    raw_content = _render_children(node, depth)
    content = raw_content.strip()
    if not content:
        return raw_content
    if node.name in {"strong", "b"}:
        return _wrap_inline(raw_content, content, "**")
    if node.name in {"em", "i"}:
        return _wrap_inline(raw_content, content, "_")
    if node.name == "a":
        href = node.attrs.get("href", "")
        linked = f"[{content}]({_link_target(href)})" if href.startswith(("https://", "http://")) else content
        return _wrap_inline(raw_content, linked, "")
    if node.name in HEADING_TAGS:
        return f"\n\n{'#' * min(6, int(node.name[1]) + 1)} {content}\n\n"
    if node.name in BLOCK_TAGS:
        return f"\n\n{content}\n\n"
    if node.name in {"ul", "ol"}:
        items = _child_elements(node, {"li"})
        rendered = "".join(_render_list_item(item, depth, index, node.name) for index, item in enumerate(items, 1))
        return f"\n{rendered}\n"
    if node.name == "blockquote":
        return f"\n\n> {content.replace(chr(10), chr(10) + '> ')}\n\n"
    if node.name in {"table", "thead", "tbody", "tfoot", "tr"}:
        return _render_table_part(node, depth)
    return raw_content


def _link_target(href: str) -> str:
    """A URL as a Markdown link target: a parenthesis or space in it would end the link early."""
    return href.replace(" ", "%20").replace("(", "%28").replace(")", "%29")


def _render_table_part(node: _Element, depth: int) -> str:
    """A whole table, or a row or row group found outside one."""
    if node.name == "table":
        return _render_table(node, depth)
    if node.name == "tr":
        return _table_row(_table_cells(node, depth))
    return f"\n{_render_children(node, depth)}\n"


def _table_rows(node: _Element) -> list[_Element]:
    """The rows of this table in document order, leaving out the rows of tables nested in its cells."""
    rows: list[_Element] = []
    for child in node.children:
        if not isinstance(child, _Element) or child.name == "table":
            continue
        if child.name == "tr":
            rows.append(child)
        rows.extend(_table_rows(child))
    return rows


def _render_table(node: _Element, depth: int) -> str:
    """A GFM table: its first row is the header, followed by the separator GFM requires."""
    rows = [cells for cells in (_table_cells(row, depth) for row in _table_rows(node)) if cells]
    if not rows:
        return ""
    width = max(len(row) for row in rows)
    lines = [_table_row([*row, *[""] * (width - len(row))]) for row in rows]
    lines.insert(1, _table_row(["---"] * width))
    return f"\n\n{''.join(lines)}\n"


def _table_cells(row: _Element, depth: int) -> list[str]:
    """A row's cells on one line each: a pipe or line break inside a cell would end the row."""
    cells = []
    for cell in _child_elements(row, {"th", "td"}):
        text = _render_children(cell, depth).strip()
        cells.append(re.sub(r"\s*\n\s*", " ", text).replace("|", "\\|"))
    return cells


def _table_row(cells: list[str]) -> str:
    return "| " + " | ".join(cells) + " |\n"


def _wrap_inline(raw: str, content: str, marker: str) -> str:
    leading = raw[: len(raw) - len(raw.lstrip())]
    trailing = raw[len(raw.rstrip()) :]
    return f"{leading}{marker}{content}{marker}{trailing}"


def _render_list_item(node: _Element, depth: int, index: int, list_tag: str) -> str:
    marker = "-" if list_tag == "ul" else f"{index}."
    content = "".join(_render_node(child, depth + 1) for child in node.children).strip()
    return f"{'  ' * depth}{marker} {content}\n"


def curated_classic_description(entity: ClassicEntity, include_legacy: bool) -> str | None:
    if entity.attributes.user_description:
        return rich_text_to_markdown(entity.attributes.user_description)
    if include_legacy:
        return rich_text_to_markdown(entity.attributes.description)
    return None


class _Conflicting:
    """The value of an attribute Purview holds two different values for: neither is migrated."""

    def __repr__(self) -> str:
        return "CONFLICTING"


CONFLICTING: Any = _Conflicting()


def _put_attribute(values: dict[str, Any], name: str, value: Any) -> None:
    """Keep one value per attribute, or mark it CONFLICTING when two sources disagree.

    Picking one would migrate a value Purview itself is unsure of, and failing would drop the
    item's other metadata with it, so only that attribute is left out.
    """
    current = values.get(name, value)
    values[name] = value if current is not CONFLICTING and current == value else CONFLICTING


def merge_attributes(entity: ClassicEntity) -> dict[str, Any]:
    merged: dict[str, Any] = {}
    for source in (
        flatten_business_attributes(entity.attributes.business_attributes),
        entity.attributes.custom_attributes,
        flatten_business_attributes(entity.attributes.managed_attributes),
        flatten_business_attributes(entity.business_attributes),
        entity.custom_attributes,
        flatten_business_attributes(entity.managed_attributes),
    ):
        for name, value in source.items():
            normalized = value.get("value") if isinstance(value, dict) and "value" in value else value
            _put_attribute(merged, name, normalized)
    return merged


def flatten_business_attributes(groups: dict[str, Any]) -> dict[str, Any]:
    """Atlas business metadata nests attributes under their group: {group: {attribute: value}}.

    Each attribute becomes its own `group.attribute` entry, the key its typedef is looked up by.
    A group value that is not a mapping of attributes is kept as it is.
    """
    flattened: dict[str, Any] = {}
    for group, value in groups.items():
        if isinstance(value, dict) and value and "value" not in value:
            flattened.update({f"{group}.{name}": item for name, item in value.items()})
        else:
            flattened[group] = value
    return flattened


def classic_term_attributes(term: ClassicTerm) -> dict[str, Any]:
    attributes = dict(term.custom_attributes)
    if term.examples:
        attributes["Examples"] = "\n".join(f"- {example}" for example in term.examples)
    if term.usage:
        attributes["Usage"] = term.usage
    for template, values in term.attributes.items():
        for name, value in values.items():
            _put_attribute(attributes, f"{template}.{name}", value)
    return attributes


def managed_attribute_values(attributes: list[ManagedAttribute]) -> dict[str, Any]:
    values: dict[str, Any] = {}
    for attribute in attributes:
        if attribute.value is None:
            continue
        _put_attribute(values, attribute.name, attribute.value)
    return values


# Purview experts land in this property, not in owners: an expert answers questions about the data,
# an owner is accountable for it. Purview attribute names never produce it (see custom_property_name).
EXPERTS_PROPERTY = "purviewExperts"


def expert_value(reference: EntityReference) -> dict[str, Any]:
    """An expert as an entityReferenceList item: the server needs its id and type."""
    value = {
        "id": str(reference.id.root),
        "type": reference.type,
        "name": reference.name,
        "fullyQualifiedName": reference.fullyQualifiedName,
        "displayName": reference.displayName,
    }
    return {key: item for key, item in value.items() if item is not None}


def merge_extensions(existing: dict[str, Any], incoming: dict[str, Any]) -> dict[str, Any]:
    """Incoming values win, except experts, which keep everyone either side names, so a rerun adds."""
    merged = {**existing, **incoming}
    if isinstance(existing.get(EXPERTS_PROPERTY), list) and EXPERTS_PROPERTY in incoming:
        experts = [*existing[EXPERTS_PROPERTY], *incoming[EXPERTS_PROPERTY]]
        merged[EXPERTS_PROPERTY] = list({str(item.get("id")): item for item in experts}.values())
    return merged


def custom_property_name(source_name: str) -> str:
    slug = re.sub(r"[^A-Za-z0-9_]+", "_", source_name).strip("_").lower() or "attribute"
    digest = hashlib.sha256(source_name.encode("utf-8")).hexdigest()[:12]
    return f"purview_{slug}_{digest}"


def normalize_attribute_value(value: Any) -> tuple[str, Any]:
    if isinstance(value, bool):
        return "string", str(value).lower()
    if isinstance(value, int):
        return "integer", value
    if isinstance(value, float):
        return "number", value
    if isinstance(value, str):
        return "string", value
    return "markdown", json.dumps(value, ensure_ascii=False, sort_keys=True, default=str)


@dataclass(frozen=True)
class AttributeType:
    """The OpenMetadata custom property type for a Purview attribute, read from its Atlas typedef."""

    data_type: str
    choices: tuple[str, ...] = ()
    multi_select: bool = False


ATLAS_TYPES = {
    "string": "string",
    "int": "integer",
    "long": "integer",
    "short": "integer",
    "byte": "integer",
    "biginteger": "integer",
    "float": "number",
    "double": "number",
    "bigdecimal": "number",
    "date": "date-cp",
}
DATE_FORMAT = "yyyy-MM-dd"


def business_attribute_types(typedefs: dict[str, Any]) -> dict[str, AttributeType]:
    """OpenMetadata property types for every business metadata attribute, keyed `group.attribute`."""
    enums = {
        definition["name"]: tuple(element["value"] for element in definition.get("elementDefs", []))
        for definition in typedefs.get("enumDefs", [])
        if definition.get("name")
    }
    types: dict[str, AttributeType] = {}
    for group in typedefs.get("businessMetadataDefs", []):
        for attribute in group.get("attributeDefs", []):
            attribute_type = _attribute_type(attribute.get("typeName") or "", enums)
            if attribute_type and group.get("name") and attribute.get("name"):
                types[f"{group['name']}.{attribute['name']}"] = attribute_type
    return types


def _attribute_type(type_name: str, enums: dict[str, tuple[str, ...]]) -> AttributeType | None:
    multi = type_name.startswith("array<") and type_name.endswith(">")
    element = type_name[6:-1] if multi else type_name
    if element in enums:
        return AttributeType("enum", enums[element], multi)
    if element == "boolean" and not multi:
        return AttributeType("enum", ("true", "false"))
    if element.casefold() in ATLAS_TYPES and not multi:
        return AttributeType(ATLAS_TYPES[element.casefold()])
    return None


def typed_attribute_value(value: Any, attribute_type: AttributeType) -> Any:
    """The value in the shape its typed custom property stores, or raise ValueError if it does not fit."""
    if attribute_type.data_type == "enum":
        values = value if isinstance(value, list) else [value]
        normalized = [str(item).lower() if isinstance(item, bool) else str(item) for item in values]
        if any(item not in attribute_type.choices for item in normalized):
            raise ValueError(f"{normalized} is not among {list(attribute_type.choices)}")
        return normalized
    if attribute_type.data_type == "date-cp":
        if isinstance(value, bool) or not isinstance(value, (int, float)):
            raise ValueError(f"Expected an epoch-millisecond date, got {value!r}")
        return datetime.fromtimestamp(value / 1000, tz=timezone.utc).strftime("%Y-%m-%d")
    if attribute_type.data_type == "integer":
        if isinstance(value, bool) or not isinstance(value, int):
            raise ValueError(f"Expected an integer, got {value!r}")
        return value
    if attribute_type.data_type == "number":
        if isinstance(value, bool) or not isinstance(value, (int, float)):
            raise ValueError(f"Expected a number, got {value!r}")
        return value
    return str(value)


def process_type_names(typedefs: dict[str, Any]) -> tuple[set[str], set[str]]:
    """All entity types that are Atlas processes, and the custom ones among them.

    A typedef Purview ships carries the scanner's serviceType; one a customer registered through
    the API usually has none. That split is how lineage drawn by hand or by a bespoke job is told
    apart from lineage a native OpenMetadata connector regenerates.
    """
    definitions = {
        definition["name"]: definition for definition in typedefs.get("entityDefs", []) if definition.get("name")
    }
    processes: set[str] = {"Process"}
    changed = True
    while changed:
        changed = False
        for name, definition in definitions.items():
            if name not in processes and processes & set(definition.get("superTypes", [])):
                processes.add(name)
                changed = True
    custom = {name for name in processes if name in definitions and not definitions[name].get("serviceType")}
    return processes, custom | {"Process"}


def column_mapping_pairs(mapping: Any) -> list[tuple[str, str]]:
    """Source and sink column names from a Purview columnMapping, in either of its two shapes.

    A mapping that cannot be read yields no pairs: the table-level edge is still worth writing.
    """
    if not mapping:
        return []
    try:
        entries = json.loads(mapping) if isinstance(mapping, str) else mapping
    except ValueError:
        return []
    pairs: list[tuple[str, str]] = []
    for entry in entries if isinstance(entries, list) else []:
        nested = entry.get("ColumnMapping") if isinstance(entry, dict) else None
        items = nested if isinstance(nested, list) else [entry]
        pairs.extend(
            (item["Source"], item["Sink"])
            for item in items
            if isinstance(item, dict)
            and isinstance(item.get("Source"), str)
            and isinstance(item.get("Sink"), str)
            and item["Source"]
            and item["Sink"]
        )
    return pairs


def tag_label(classification: str, name: str) -> TagLabel:
    return TagLabel(
        tagFQN=TagFQN(f"{classification}.{fqn.quote_name(name)}"),
        name=name,
        source=TagSource.Classification,
        labelType=LabelType.Manual,
        state=State.Confirmed,
    )


def merge_labels(existing: Iterable[TagLabel] | None, imported: Iterable[TagLabel] | None) -> list[TagLabel]:
    labels = {(label.source, label.tagFQN.root): label for label in existing or []}
    for label in imported or []:
        labels.setdefault((label.source, label.tagFQN.root), label)
    return list(labels.values())


def map_status(status: str | None) -> str | None:
    return STATUS_MAP.get((status or "").upper())


def map_data_product_type(product_type: str | None) -> str | None:
    return DATA_PRODUCT_TYPE_MAP.get(product_type or "")


def product_description(
    description: str | None, business_use: str | None, documentation: list, terms_of_use: list
) -> str:
    sections = [rich_text_to_markdown(description) or ""]
    business_use_markdown = rich_text_to_markdown(business_use)
    if business_use_markdown:
        sections.append(f"## Business use\n\n{business_use_markdown}")
    for title, links in (("Documentation", documentation), ("Terms of use", terms_of_use)):
        entries = [
            f"- [{link.name or link.url}]({link.url})" for link in links if link.url.startswith(("https://", "http://"))
        ]
        if entries:
            sections.append(f"## {title}\n\n" + "\n".join(entries))
    return "\n\n".join(section for section in sections if section)


ROLE_RULE = re.compile(r"^purviewdatagovernancerole_builtin_(?P<role>[a-z0-9-]+):(?P<scope>.+)$")


def domain_role_ids(policies: Iterable[dict[str, Any]]) -> dict[str, dict[str, list[str]]]:
    """Principals of every built-in role on each business domain: {domain: {role: [object ids]}}."""
    roles: dict[str, dict[str, set[str]]] = {}
    for policy in policies:
        properties = policy.get("properties", {})
        entity = properties.get("entity", {})
        if entity.get("type") != "BusinessDomainReference" or not entity.get("referenceName"):
            continue
        domain_id = entity["referenceName"]
        for rule in properties.get("attributeRules", []):
            parsed = ROLE_RULE.match(rule.get("name") or "")
            if parsed is None or parsed["scope"] != domain_id:
                continue
            for disjunction in rule.get("dnfCondition", []):
                for condition in disjunction:
                    if condition.get("attributeName") in {"principal.microsoft.id", "principal.microsoft.groups"}:
                        principals = roles.setdefault(domain_id, {}).setdefault(parsed["role"], set())
                        principals.update(condition.get("attributeValueIncludedIn", []))
    return {
        domain_id: {role: sorted(principals) for role, principals in by_role.items()}
        for domain_id, by_role in roles.items()
    }


def domain_owner_ids(policies: Iterable[dict[str, Any]]) -> dict[str, list[str]]:
    return {
        domain_id: by_role["business-domain-owner"]
        for domain_id, by_role in domain_role_ids(policies).items()
        if "business-domain-owner" in by_role
    }


def hierarchy_order(items: list[Any], parent_id: Any, identifier: Any = None) -> tuple[list[Any], list[Any]]:
    """Items ordered parents first, and the items that cannot be placed.

    An item is placed when every ancestor is in ``items``. One whose parent is missing (the
    migration identity may not see it), sits in a cycle, repeats an identifier, or descends from
    such an item is returned separately, so the caller can report it and migrate the rest.
    """
    get_id = identifier or (lambda item: item.id)
    pending: dict[Any, Any] = {}
    skipped: list[Any] = []
    for item in items:
        if get_id(item) in pending:
            skipped.append(item)
        else:
            pending[get_id(item)] = item
    ordered: list[Any] = []
    placed: set[Any] = set()
    while ready := [item for key, item in pending.items() if parent_id(item) in (None, *placed)]:
        for item in ready:
            ordered.append(item)
            placed.add(get_id(item))
            pending.pop(get_id(item))
    return ordered, [*skipped, *pending.values()]


def _policy_items(items: Any, name_key: str) -> list[dict[str, Any]]:
    """Policy list entries as mappings; an entry given as a bare string is taken as its name."""
    if not isinstance(items, list):
        return []
    return [item if isinstance(item, dict) else {name_key: str(item)} for item in items if item]


def access_policy_text(policies: dict[str, Any]) -> tuple[str, list[str]]:
    """A data product's Purview access policy as Markdown, and the approvers it names."""
    lines: list[str] = []
    flags = (
        ("managerApprovalRequired", "Manager approval required"),
        ("privacyComplianceApprovalRequired", "Privacy and compliance approval required"),
        ("termsOfUseRequired", "Requesters must accept the terms of use"),
        ("dataCopyPermitted", "Copying the data is permitted"),
        ("partnerSharingPermitted", "Sharing with partners is permitted"),
        ("customerSharingPermitted", "Sharing with customers is permitted"),
    )
    for key, label in flags:
        if key in policies and policies[key] is not None:
            lines.append(f"- {label}: {'yes' if policies[key] else 'no'}")
    if policies.get("maximumAccessDuration"):
        lines.append(f"- Maximum access duration: {policies['maximumAccessDuration']}")
    for use_case in _policy_items(policies.get("permittedUseCases"), "title"):
        title = use_case.get("title") or "Permitted use"
        lines.append(
            f"- Permitted use: {title}" + (f" — {use_case['description']}" if use_case.get("description") else "")
        )
    for attestation in _policy_items(policies.get("attestations"), "displayName"):
        required = " (required)" if attestation.get("required") else ""
        lines.append(f"- Attestation: {attestation.get('displayName') or 'Unnamed'}{required}")
    approvers = [
        approver.get("email") or approver.get("displayName") or approver.get("objectId")
        for approver in _policy_items(policies.get("approvers"), "displayName")
    ]
    approvers = [approver for approver in approvers if approver]
    if approvers:
        lines.append(f"- Approvers: {', '.join(approvers)}")
    return "\n".join(lines), approvers
