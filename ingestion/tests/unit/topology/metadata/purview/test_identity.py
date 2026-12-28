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

from unittest.mock import MagicMock
from uuid import uuid4

import pytest

from metadata.generated.schema.entity.teams.team import Team
from metadata.generated.schema.entity.teams.user import User
from metadata.ingestion.source.metadata.purview.identity import IdentityResolver
from metadata.ingestion.source.metadata.purview.models import Contact


def resolver(users, teams=(), limit=100):
    metadata = MagicMock()
    metadata.list_all_entities.side_effect = lambda entity, **_: iter(users if entity is User else teams)
    warnings = []
    return IdentityResolver(metadata, limit, lambda key, reason: warnings.append((key, reason))), metadata, warnings


def test_external_id_is_preferred_over_email():
    user = User(id=uuid4(), name="alex", email="alex@example.com", externalId="entra-user")
    other = User(id=uuid4(), name="other", email="alex@example.com", externalId="other-user")
    identity, _, warnings = resolver([user, other])

    reference = identity.resolve(Contact(id="entra-user", description="alex@example.com"), "asset-1")

    assert reference.id == user.id
    assert warnings == []


def test_exact_email_fallback_and_unresolved_contact_never_create_identity():
    user = User(id=uuid4(), name="alex", email="alex@example.com")
    identity, metadata, warnings = resolver([user])

    assert identity.resolve(Contact(description="alex@example.com"), "asset-1").id == user.id
    assert identity.resolve(Contact(id="missing", description="Not an email"), "asset-2") is None
    assert "asset-2" in warnings[0][0]
    metadata.create.assert_not_called()
    metadata.create_or_update.assert_not_called()


def test_duplicate_email_and_identity_limit_fail_closed():
    duplicate_a = User(id=uuid4(), name="a", email="same@example.com")
    duplicate_b = User(id=uuid4(), name="b", email="same@example.com")
    identity, _, warnings = resolver([duplicate_a, duplicate_b])

    assert identity.resolve(Contact(description="same@example.com"), "asset") is None
    assert "Multiple" in warnings[0][1]


def test_an_oversized_or_unreadable_inventory_assigns_no_owners_and_is_read_once():
    user = User(id=uuid4(), name="a", email="a@example.com", externalId="a")
    bounded, metadata, warnings = resolver([user, User(id=uuid4(), name="b", email="b@example.com")], limit=1)

    assert bounded.resolve(Contact(id="a"), "asset-1") is None
    assert bounded.resolve(Contact(id="a"), "asset-2") is None
    assert len(warnings) == 1
    assert "identityLimit=1" in warnings[0][1]
    assert metadata.list_all_entities.call_count == 1

    failing, metadata, warnings = resolver([])
    metadata.list_all_entities.side_effect = ConnectionError("server down")

    assert failing.resolve(Contact(id="a"), "asset") is None
    assert failing.resolve_roles({"owner": [Contact(id="a")]}, "asset") == ([], [])
    assert len(warnings) == 1


def test_groups_count_as_owners_but_other_team_types_do_not():
    group = Team(id=uuid4(), name="finance", teamType="Group", email="finance@example.com")
    department = Team(id=uuid4(), name="sales", teamType="Department", email="sales@example.com")
    user = User(id=uuid4(), name="alex", email="alex@corp.com", scimUserName="alex@tenant.onmicrosoft.com")
    identity, _, warnings = resolver([user], [group, department])

    owners, experts = identity.resolve_roles(
        {
            "Owner": [Contact(description="finance@example.com"), Contact(description="sales@example.com")],
            "Expert": [Contact(description="ALEX@tenant.onmicrosoft.com")],
            "Reader": [Contact(description="alex@corp.com")],
        },
        "asset",
    )

    assert [(reference.name, reference.type) for reference in owners] == [("finance", "team")]
    assert [reference.name for reference in experts] == ["alex"]
    assert len(warnings) == 1


def test_matching_ignores_case_and_ambiguous_external_ids_assign_nobody():
    first = User(id=uuid4(), name="a", email="a@example.com", externalId="Shared-Id")
    second = User(id=uuid4(), name="b", email="b@example.com", externalId="shared-id")
    third = User(id=uuid4(), name="c", email="C.Person@Example.com", externalId="solo")
    identity, _, warnings = resolver([first, second, third])

    assert identity.resolve(Contact(id="SHARED-ID", description="a@example.com"), "asset") is None
    assert "externalId" in warnings[0][1]
    assert identity.resolve(Contact(id="SOLO"), "asset").id == third.id
    assert identity.resolve(Contact(description="c.person@example.COM"), "asset").id == third.id


@pytest.mark.parametrize("contact", [Contact(), Contact(description="   "), Contact(description="Finance team")])
def test_contacts_without_an_id_or_email_are_unresolved_not_guessed(contact):
    identity, _, warnings = resolver([User(id=uuid4(), name="finance team", email="finance@example.com")])

    assert identity.resolve(contact, "asset") is None
    assert len(warnings) == 1


def test_one_person_in_several_roles_is_listed_once_per_role():
    user = User(id=uuid4(), name="alex", email="alex@example.com", externalId="alex")
    identity, _, _ = resolver([user])

    owners, experts = identity.resolve_roles(
        {
            "owner": [Contact(id="alex"), Contact(description="alex@example.com")],
            "Steward": [Contact(id="alex")],
            "expert": [Contact(id="alex"), Contact(id="alex")],
        },
        "asset",
    )

    assert [reference.name for reference in owners] == ["alex"]
    assert [reference.name for reference in experts] == ["alex"]


def test_the_inventory_is_read_once_for_the_whole_run():
    identity, metadata, _ = resolver([User(id=uuid4(), name="a", email="a@example.com", externalId="a")])

    for _ in range(3):
        identity.resolve(Contact(id="a"), "asset")

    assert metadata.list_all_entities.call_count == 2
