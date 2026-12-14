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

import json

import pytest

from metadata.ingestion.source.metadata.purview.models import ClassicEntity, ClassicTerm, ManagedAttribute
from metadata.ingestion.source.metadata.purview.utils import (
    CONFLICTING,
    AttributeType,
    access_policy_text,
    business_attribute_types,
    classic_term_attributes,
    column_mapping_pairs,
    curated_classic_description,
    domain_owner_ids,
    domain_role_ids,
    flatten_business_attributes,
    hierarchy_order,
    managed_attribute_values,
    map_data_product_type,
    map_status,
    merge_attributes,
    normalize_attribute_value,
    process_type_names,
    rich_text_to_markdown,
    typed_attribute_value,
)


def test_rich_text_is_converted_without_active_or_unsafe_html():
    value = '<h1>Overview</h1><p>Hello <strong>world</strong>.</p><ul><li>One</li></ul><script>alert(1)</script><a href="javascript:alert(1)">link</a>'

    markdown = rich_text_to_markdown(value)

    assert "## Overview" in markdown
    assert "**world**" in markdown
    assert "- One" in markdown
    assert "script" not in markdown
    assert "javascript:" not in markdown
    assert rich_text_to_markdown("<p>Hello <strong>world</strong> <em>again</em>.</p>") == "Hello **world** _again_."


def test_user_description_wins_and_legacy_description_is_opt_in():
    entity = ClassicEntity.model_validate(
        {
            "guid": "asset",
            "typeName": "azure_sql_table",
            "attributes": {"description": "Scanner text", "userDescription": "<p>Curated text</p>"},
        }
    )
    assert curated_classic_description(entity, include_legacy=False) == "Curated text"

    entity.attributes.user_description = None
    assert curated_classic_description(entity, include_legacy=False) is None
    assert curated_classic_description(entity, include_legacy=True) == "Scanner text"


def test_classic_term_template_attributes_are_preserved_with_template_names():
    term = ClassicTerm.model_validate(
        {
            "guid": "term",
            "name": "Revenue",
            "attributes": {"Finance Template": {"Retention": "7 years"}},
            "customAttributes": {"Source note": "Curated"},
            "resources": [{"displayName": "Reference", "url": "https://example.com"}],
        }
    )

    assert classic_term_attributes(term) == {
        "Source note": "Curated",
        "Finance Template.Retention": "7 years",
    }
    assert term.resources[0].name == "Reference"


def test_domain_policy_reader_roles_are_not_imported_as_owners():
    policies = [
        {
            "properties": {
                "entity": {"type": "BusinessDomainReference", "referenceName": "domain-1"},
                "attributeRules": [
                    {
                        "name": "purviewdatagovernancerole_builtin_business-domain-owner:domain-1",
                        "dnfCondition": [
                            [{"attributeName": "principal.microsoft.id", "attributeValueIncludedIn": ["owner"]}]
                        ],
                    },
                    {
                        "name": "purviewdatagovernancerole_builtin_business-domain-reader:domain-1",
                        "dnfCondition": [
                            [{"attributeName": "principal.microsoft.id", "attributeValueIncludedIn": ["reader"]}]
                        ],
                    },
                ],
            }
        }
    ]

    assert domain_owner_ids(policies) == {"domain-1": ["owner"]}


def test_hierarchy_orders_parents_first_and_sets_aside_what_it_cannot_place():
    class Item:
        def __init__(self, identifier, parent=None):
            self.id = identifier
            self.parent_id = parent

        def __repr__(self):
            return self.id

    items = [
        Item("grandchild", "child"),
        Item("child", "root"),
        Item("root"),
        Item("orphan", "missing"),
        Item("below-orphan", "orphan"),
        Item("a", "b"),
        Item("b", "a"),
        Item("root", None),
    ]

    ordered, skipped = hierarchy_order(items, lambda item: item.parent_id)

    assert [item.id for item in ordered] == ["root", "child", "grandchild"]
    assert sorted(item.id for item in skipped) == ["a", "b", "below-orphan", "orphan", "root"]


def test_string_values_are_not_coerced_to_numbers():
    assert normalize_attribute_value("00123") == ("string", "00123")
    assert normalize_attribute_value(123) == ("integer", 123)
    assert normalize_attribute_value(True) == ("string", "true")


@pytest.mark.parametrize(
    ("status", "expected"),
    [
        ("PUBLISHED", "Approved"),
        ("DRAFT", "Draft"),
        ("EXPIRED", "Deprecated"),
        ("Approved", "Approved"),
        ("Alert", "In Review"),
        ("Expired", "Deprecated"),
        ("Unknown", None),
        (None, None),
    ],
)
def test_unified_and_classic_statuses_map_to_entity_status(status, expected):
    assert map_status(status) == expected


@pytest.mark.parametrize(
    ("product_type", "expected"),
    [
        ("DashboardsOrReports", "REPORTS"),
        ("SemanticModel", "ANALYTIC_VIEW"),
        ("AI", "ALGORITHM"),
        ("Master", "DATASET"),
    ],
)
def test_data_product_types_map_to_odps(product_type, expected):
    assert map_data_product_type(product_type) == expected


def test_data_product_types_without_an_odps_match_are_left_unset():
    assert map_data_product_type("BusinessSystemOrApplication") is None
    assert map_data_product_type(None) is None


def test_classic_term_examples_and_usage_become_attributes():
    term = ClassicTerm.model_validate(
        {"guid": "g", "name": "Revenue", "examples": ["Q1 sales", "Q2 sales"], "usage": "Finance reporting"}
    )

    attributes = classic_term_attributes(term)

    assert attributes["Examples"] == "- Q1 sales\n- Q2 sales"
    assert attributes["Usage"] == "Finance reporting"


def test_domain_roles_are_read_for_every_builtin_role():
    def rule(role, ids):
        return {
            "name": f"purviewdatagovernancerole_builtin_{role}:d1",
            "dnfCondition": [[{"attributeName": "principal.microsoft.id", "attributeValueIncludedIn": ids}]],
        }

    policies = [
        {
            "properties": {
                "entity": {"type": "BusinessDomainReference", "referenceName": "d1"},
                "attributeRules": [rule("business-domain-owner", ["o1"]), rule("data-steward", ["s1", "s2"])],
            }
        }
    ]

    assert domain_role_ids(policies) == {"d1": {"business-domain-owner": ["o1"], "data-steward": ["s1", "s2"]}}


def test_business_metadata_typedefs_give_property_types():
    typedefs = {
        "enumDefs": [{"name": "Tier", "elementDefs": [{"value": "Gold"}, {"value": "Silver"}]}],
        "businessMetadataDefs": [
            {
                "name": "Gov",
                "attributeDefs": [
                    {"name": "tier", "typeName": "Tier"},
                    {"name": "tiers", "typeName": "array<Tier>"},
                    {"name": "reviewed", "typeName": "date"},
                    {"name": "count", "typeName": "long"},
                    {"name": "flag", "typeName": "boolean"},
                    {"name": "notes", "typeName": "array<string>"},
                ],
            }
        ],
    }

    types = business_attribute_types(typedefs)

    assert types["Gov.tier"] == AttributeType("enum", ("Gold", "Silver"))
    assert types["Gov.tiers"] == AttributeType("enum", ("Gold", "Silver"), multi_select=True)
    assert types["Gov.reviewed"] == AttributeType("date-cp")
    assert types["Gov.count"] == AttributeType("integer")
    assert types["Gov.flag"] == AttributeType("enum", ("true", "false"))
    assert "Gov.notes" not in types
    assert typed_attribute_value(1764892800000, types["Gov.reviewed"]) == "2025-12-05"
    assert typed_attribute_value(True, types["Gov.flag"]) == ["true"]
    with pytest.raises(ValueError, match="not among"):
        typed_attribute_value("Bronze", types["Gov.tier"])


def test_business_attributes_are_flattened_to_group_and_attribute():
    assert flatten_business_attributes({"Gov": {"tier": "Gold"}, "Plain": "x", "Wrapped": {"value": 1}}) == {
        "Gov.tier": "Gold",
        "Plain": "x",
        "Wrapped": {"value": 1},
    }


def test_only_custom_processes_count_as_purview_only_lineage():
    typedefs = {
        "entityDefs": [
            {"name": "adf_copy_activity", "superTypes": ["Process"], "serviceType": "Azure Data Factory"},
            {"name": "my_etl", "superTypes": ["Process"]},
            {"name": "my_etl_step", "superTypes": ["my_etl"]},
            {"name": "azure_sql_table", "superTypes": ["DataSet"], "serviceType": "Azure SQL"},
        ]
    }

    processes, custom = process_type_names(typedefs)

    assert processes == {"Process", "adf_copy_activity", "my_etl", "my_etl_step"}
    assert custom == {"Process", "my_etl", "my_etl_step"}


def test_column_mapping_reads_both_purview_shapes():
    direct = json.dumps([{"Source": "a", "Sink": "b"}])
    process = json.dumps([{"DatasetMapping": {}, "ColumnMapping": [{"Source": "c", "Sink": "d"}]}])

    assert column_mapping_pairs(direct) == [("a", "b")]
    assert column_mapping_pairs(process) == [("c", "d")]
    assert column_mapping_pairs(None) == []


def test_access_policy_is_rendered_with_its_approvers():
    text, approvers = access_policy_text(
        {
            "managerApprovalRequired": True,
            "dataCopyPermitted": False,
            "permittedUseCases": [{"title": "Analytics", "description": "Internal reporting"}],
            "attestations": [{"displayName": "No copies", "required": True}],
            "approvers": [{"email": "a@example.com"}, {"displayName": "Data owners"}],
        }
    )

    assert "- Manager approval required: yes" in text
    assert "- Copying the data is permitted: no" in text
    assert "- Permitted use: Analytics — Internal reporting" in text
    assert "- Attestation: No copies (required)" in text
    assert approvers == ["a@example.com", "Data owners"]


def test_rich_text_keeps_structure_links_and_tables():
    value = (
        '<p>See <a href="https://wiki.example.com/rev">the policy</a> and <a href="/relative">this</a>.</p>'
        "<blockquote>Quoted<br>twice</blockquote>"
        "<ol><li>First<ul><li>Nested</li></ul></li><li>Second</li></ol>"
        "<table><tr><th>Field</th><th>Rule</th></tr><tr><td>id</td><td>unique</td></tr></table>"
        "<p><!-- hidden --><i> </i></p>"
    )

    markdown = rich_text_to_markdown(value)

    assert "[the policy](https://wiki.example.com/rev)" in markdown
    assert "this" in markdown
    assert "/relative" not in markdown
    assert "> Quoted" in markdown
    assert "1. First" in markdown
    assert "Nested" in markdown
    assert "2. Second" in markdown
    assert "| Field | Rule |\n| --- | --- |\n| id | unique |" in markdown
    assert "hidden" not in markdown
    assert rich_text_to_markdown("<p> </p>") is None
    assert rich_text_to_markdown(None) is None


def test_plain_text_from_purview_is_kept_as_written():
    assert rich_text_to_markdown("Revenue, net of refunds") == "Revenue, net of refunds"


@pytest.mark.parametrize(
    ("value", "kind", "expected"),
    [
        (True, "string", "true"),
        (42, "integer", 42),
        (1.5, "number", 1.5),
        ("00123", "string", "00123"),
        ({"b": 1, "a": [2]}, "markdown", '{"a": [2], "b": 1}'),
    ],
)
def test_untyped_attribute_values_keep_their_shape(value, kind, expected):
    assert normalize_attribute_value(value) == (kind, expected)


@pytest.mark.parametrize(
    ("value", "attribute_type"),
    [
        ("2025-12-05", AttributeType("date-cp")),
        (True, AttributeType("integer")),
        (1.5, AttributeType("integer")),
        ("12", AttributeType("number")),
        ("Bronze", AttributeType("enum", ("Gold", "Silver"))),
    ],
)
def test_values_that_do_not_fit_their_typedef_are_rejected(value, attribute_type):
    with pytest.raises(ValueError):
        typed_attribute_value(value, attribute_type)


def test_typed_values_are_converted_for_their_property():
    tiers = AttributeType("enum", ("Gold", "Silver"), multi_select=True)

    assert typed_attribute_value(["Gold", "Silver"], tiers) == ["Gold", "Silver"]
    assert typed_attribute_value(True, AttributeType("enum", ("true", "false"))) == ["true"]
    assert typed_attribute_value(7, AttributeType("number")) == 7


def test_conflicting_attribute_values_are_marked_and_the_others_kept():
    term = ClassicTerm.model_validate(
        {
            "guid": "t",
            "name": "Revenue",
            "customAttributes": {"Gov.tier": "Gold", "Gov.steward": "Ops"},
            "attributes": {"Gov": {"tier": "Silver", "steward": "Ops"}},
        }
    )

    assert classic_term_attributes(term) == {"Gov.tier": CONFLICTING, "Gov.steward": "Ops"}
    assert managed_attribute_values(
        [
            ManagedAttribute(name="Tier", value="Gold"),
            ManagedAttribute(name="Tier", value="Silver"),
            ManagedAttribute(name="Tier", value="Gold"),
            ManagedAttribute(name="Region", value="EU"),
        ]
    ) == {"Tier": CONFLICTING, "Region": "EU"}
    entity = ClassicEntity.model_validate(
        {
            "guid": "a",
            "typeName": "azure_sql_table",
            "attributes": {"qualifiedName": "q", "customAttributes": {"tier": "Gold"}},
            "customAttributes": {"tier": "Silver", "region": "EU"},
        }
    )
    assert merge_attributes(entity) == {"tier": CONFLICTING, "region": "EU"}


def test_access_policy_entries_may_be_strings_or_objects():
    text, approvers = access_policy_text(
        {
            "managerApprovalRequired": None,
            "termsOfUseRequired": False,
            "permittedUseCases": ["Reporting", {"title": "ML", "description": "Training only"}, None],
            "attestations": ["I will not share", {"displayName": "PII training", "required": True}],
            "approvers": ["governance@example.com", {"objectId": "oid-1"}, {}],
            "maximumAccessDuration": "P90D",
        }
    )

    assert "Manager approval" not in text
    assert "- Requesters must accept the terms of use: no" in text
    assert "- Permitted use: Reporting" in text
    assert "- Permitted use: ML — Training only" in text
    assert "- Attestation: I will not share" in text
    assert "- Attestation: PII training (required)" in text
    assert "- Maximum access duration: P90D" in text
    assert approvers == ["governance@example.com", "oid-1"]
    assert access_policy_text({"permittedUseCases": "not a list"}) == ("", [])


@pytest.mark.parametrize(
    "mapping",
    [None, "", "not json", "{}", "[1, 2]", '[{"Source": {"name": "a"}, "Sink": "b"}]', '[{"Source": "a"}]'],
)
def test_unreadable_column_mappings_give_no_pairs(mapping):
    assert column_mapping_pairs(mapping) == []


def test_table_cells_keep_their_row_and_short_rows_are_padded():
    value = (
        "<table><tr><th>Field</th><th>Rule</th></tr>"
        "<tr><td>a|b</td><td><p>one</p><p>two</p></td></tr>"
        "<tr><td>short</td></tr></table>"
    )

    assert rich_text_to_markdown(value) == "| Field | Rule |\n| --- | --- |\n| a\\|b | one two |\n| short |  |"


@pytest.mark.parametrize(
    ("value", "expected"),
    [
        ("<b>unclosed bold", "**unclosed bold**"),
        ("text</i> stray end", "text stray end"),
        ("<b><i>x</b>y", "**_x_**y"),
        ("a<br>b<br/>c</br>d", "a  \nb  \ncd"),
        ("<ul><li>one<ol><li>a</li><li>b</li></ol></li><li>two</li></ul>", "- one\n  1. a\n  2. b\n- two"),
        ("a&nbsp;b &amp; c &lt;d&gt;", "a b & c &lt;d&gt;"),
        ("x <!-- c --> y<script>alert(1)</script>z", "x yz"),
        ("<!DOCTYPE html><p>doc</p>", "doc"),
        ("<?xml version='1.0'?><p>pi</p>", "pi"),
        ("<B>Upper</B>", "**Upper**"),
        ("<p>a</p>tail text", "a\n\ntail text"),
        ("<img src=x>after", "after"),
    ],
)
def test_rich_text_follows_the_markup_as_written(value, expected):
    """Unclosed and stray tags, void elements, entities and markup that is not content, such as comments."""
    assert rich_text_to_markdown(value) == expected


def test_escaped_markup_in_rich_text_stays_text():
    rendered = rich_text_to_markdown("<p>&lt;img src=x onerror=alert(1)&gt; is shown, not run</p>")

    assert rendered == "&lt;img src=x onerror=alert(1)&gt; is shown, not run"


def test_deeply_nested_rich_text_is_rendered_not_dropped():
    rendered = rich_text_to_markdown("<span>" * 400 + "<b>deep</b> text" + "</span>" * 400 + " <i>after</i>")

    # Formatting past the nesting limit is dropped; the text and what follows it are kept.
    assert rendered == "deep text _after_"


def test_a_link_target_with_a_parenthesis_or_space_keeps_the_whole_url():
    rendered = rich_text_to_markdown('<a href="https://x.com/a)b c">docs</a>')

    assert rendered == "[docs](https://x.com/a%29b%20c)"
