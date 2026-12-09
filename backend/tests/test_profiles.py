import json
import os
from hashlib import sha256
from decimal import Decimal
from concurrent.futures import ThreadPoolExecutor
from datetime import timedelta
from pathlib import Path
from uuid import UUID, uuid4

import pytest
from alembic import command
from alembic.autogenerate import compare_metadata
from alembic.config import Config
from alembic.migration import MigrationContext
from fastapi.testclient import TestClient
from sqlalchemy import create_engine, func, make_url, update
from sqlalchemy.orm import Session

from tracker_api.main import create_app
from tracker_api.models import AccessSession, Base, HouseholdInvite, LoginChallenge, User
from tracker_api.sessions import issue_session, token_digest
from tracker_api import federated


@pytest.fixture
def postgresql():
    url = make_url(os.environ["TEST_DATABASE_URL"])
    if url.get_backend_name() != "postgresql":
        pytest.fail("Integration tests require a dedicated PostgreSQL test database.")
    admin = create_engine(url)
    schema = f"tracker_test_{uuid4().hex}"
    scoped_url = url.update_query_dict({"options": f"-c search_path={schema}"})
    engine = create_engine(scoped_url)
    try:
        with admin.begin() as db:
            db.exec_driver_sql(f"CREATE SCHEMA {schema}")
        config = Config(str(Path(__file__).resolve().parents[1] / "alembic.ini"))
        with engine.begin() as db:
            config.attributes["connection"] = db
            command.upgrade(config, "head")
        yield scoped_url.render_as_string(hide_password=False), engine
    finally:
        engine.dispose()
        with admin.begin() as db:
            db.exec_driver_sql(f"DROP SCHEMA IF EXISTS {schema} CASCADE")
        admin.dispose()


def account(engine, lifetime=timedelta(hours=1)):
    with Session(engine) as db, db.begin():
        user = User()
        db.add(user)
        token = issue_session(db, user, lifetime=lifetime)
        return str(user.id), token


def headers(token):
    return {"Authorization": f"Bearer {token}"}


def test_profiles_are_isolated_between_accounts(postgresql):
    url, engine = postgresql
    first_id, first_token = account(engine)
    second_id, second_token = account(engine)
    first, second = headers(first_token), headers(second_token)

    with TestClient(create_app(url)) as api:
        assert api.get("/v1/me", headers=first).json() == {"id": first_id}
        assert api.get("/v1/me", headers=second).json() == {"id": second_id}
        a = api.post("/v1/profiles", headers=first, json={"name": "First profile"})
        b = api.post("/v1/profiles", headers=second, json={"name": "Second profile"})
        assert a.status_code == b.status_code == 201
        assert api.get("/v1/profiles", headers=first).json() == [a.json()]
        assert api.get("/v1/profiles", headers=second).json() == [b.json()]

        path = f"/v1/profiles/{a.json()['id']}"
        assert api.get(path, headers=second).status_code == 404
        assert api.patch(path, headers=second, json={"name": "Foreign edit"}).status_code == 404
        assert api.get(path, headers=first).json() == a.json()
        renamed = api.patch(path, headers=first, json={"name": " Updated profile "})
        assert renamed.status_code == 200
        assert renamed.json()["name"] == "Updated profile"
        spoofed = api.post("/v1/profiles", headers=second, json={"name": "Wrong owner", "user_id": first_id})
        assert spoofed.status_code == 422
        assert api.get("/v1/profiles", headers=second).json() == [b.json()]


def test_snapshot_sync_preserves_data_and_serializes_writers(postgresql):
    url, engine = postgresql
    owner_id, owner_token = account(engine)
    _, outsider_token = account(engine)
    with Session(engine) as db, db.begin():
        device_token = issue_session(db, db.get_one(User, UUID(owner_id)), lifetime=timedelta(hours=1))
    owner, device, outsider = map(headers, (owner_token, device_token, outsider_token))
    data = {"version": 2, "inventory": [{"id": "demo", "quantity": 1.5}], "schedules": [],
            "inventoryHistory": [], "medicationHistory": {}}
    with TestClient(create_app(url)) as api:
        profile_id = api.post("/v1/profiles", headers=owner, json={"name": "Sync test"}).json()["id"]
        path = f"/v1/profiles/{profile_id}/snapshot"
        assert api.get(path, headers=device).json() == {"revision": 0, "snapshot": None}
        assert api.get(path, headers=outsider).status_code == 404
        write = {"revision": 0, "snapshot": json.dumps(data)}
        assert api.put(path, headers=outsider, json=write).status_code == 404
        assert api.put(path, headers=owner, json={**write, "snapshot": "{}"}).status_code == 422
        assert api.put(path, headers=owner, json=write).json() == {**write, "revision": 1}
        assert api.get(path, headers=device).json() == {**write, "revision": 1}

        def update_device(auth, quantity):
            updated = {**data, "inventory": [{"id": "demo", "quantity": quantity}]}
            return api.put(path, headers=auth, json={"revision": 1, "snapshot": json.dumps(updated)})

        with ThreadPoolExecutor(max_workers=2) as pool:
            first = pool.submit(update_device, owner, 2.5)
            second = pool.submit(update_device, device, 3.5)
            results = [first.result(), second.result()]
        assert sorted(response.status_code for response in results) == [200, 409]
        assert api.get(path, headers=device).json() == next(result.json() for result in results if result.is_success)
        assert api.get(path, headers=device).json()["revision"] == 2


def test_household_provisioning_reuses_local_identifiers(postgresql):
    url, engine = postgresql
    owner = headers(account(engine)[1])
    with TestClient(create_app(url)) as api:
        details = {"name": "Дом", "owner_name": "Я", "source_id": str(uuid4())}
        home = api.post("/v1/households", headers=owner, json=details).json()
        assert api.post("/v1/households", headers=owner, json=details).json() == home
        assert api.get("/v1/households", headers=owner).json() == [home]
        path = f"/v1/households/{home['id']}/people"
        person = {"name": "Анна", "source_id": "person-existing"}
        created = api.post(path, headers=owner, json=person).json()
        assert api.post(path, headers=owner, json=person).json() == created
        assert len(api.get(path, headers=owner).json()) == 2


def test_household_invitation_links_existing_person_once(postgresql):
    url, engine = postgresql
    owner, guest, outsider = (headers(account(engine)[1]) for _ in range(3))
    invite_path = "/v1/household-invitations"
    with TestClient(create_app(url)) as api:
        home = api.post("/v1/households", headers=owner, json={"name": "Дом", "owner_name": "Артур"})
        assert home.status_code == 201
        path = f"/v1/households/{home.json()['id']}"
        person = api.post(path + "/people", headers=owner, json={"name": "Анна"}).json()
        generate = path + f"/people/{person['id']}/invite"
        assert api.get(path + "/people", headers=outsider).status_code == 404
        assert api.post(generate, headers=guest).status_code == 404

        def new_invite():
            response = api.post(generate, headers=owner)
            assert response.status_code == 201
            assert response.headers["Cache-Control"] == "no-store"
            return response.json()["code"]

        expired = new_invite()
        with engine.begin() as db:
            db.execute(update(HouseholdInvite).values(expires_at=func.now()))
        assert api.post(invite_path + "/claim", headers=guest, json={"code": expired}).status_code == 404
        superseded = new_invite()
        code = new_invite()
        preview = api.post(invite_path + "/preview", headers=guest, json={"code": code})
        assert preview.json()["person_name"] == "Анна"
        assert api.post(invite_path + "/claim", headers=guest, json={"code": superseded}).status_code == 404
        assert api.post(invite_path + "/claim", headers=owner, json={"code": code}).status_code == 409

        def claim(auth):
            return api.post(invite_path + "/claim", headers=auth, json={"code": code})

        with ThreadPoolExecutor(max_workers=2) as pool:
            first = pool.submit(claim, guest)
            second = pool.submit(claim, outsider)
            first_result, second_result = first.result(), second.result()
        assert sorted([first_result.status_code, second_result.status_code]) == [200, 404]
        winner, loser = (guest, outsider) if first_result.is_success else (outsider, guest)
        assert (first_result if first_result.is_success else second_result).json()["person_id"] == person["id"]
        assert claim(loser).status_code == 404
        assert api.get(path + "/people", headers=loser).status_code == 404
        assert api.get(path + "/people", headers=winner).json() == [
            {**person, "claimed": True, "owner_can_mark": False, "owner_can_read": False}
        ]
        changed = api.put(path + "/delegation", headers=winner,
                          json={"owner_can_read": True, "owner_can_mark": False})
        assert changed.status_code == 200
        assert changed.json()["owner_can_read"] is True
        assert api.get("/v1/households", headers=winner).json()[0]["is_owner"] is False


def test_household_stock_is_shared_and_intake_retries_are_atomic(postgresql):
    url, engine = postgresql
    _, owner_token = account(engine)
    _, member_token = account(engine)
    _, outsider_token = account(engine)
    owner, resident, outsider = map(headers, (owner_token, member_token, outsider_token))
    with TestClient(create_app(url)) as client:
        home = client.post("/v1/households", json={"name": "Home", "owner_name": "Owner"}, headers=owner).json()
        root = f"/v1/households/{home['id']}"
        person = client.post(f"{root}/people", json={"name": "Resident"}, headers=owner).json()
        code = client.post(f"{root}/people/{person['id']}/invite", headers=owner).json()["code"]
        assert client.post("/v1/household-invitations/claim", json={"code": code}, headers=resident).status_code == 200
        stock = {"name": "Example", "unit": "ml", "tracking_mode": "precise", "quantity": "0.3"}
        assert client.put(f"{root}/stock/item", json=stock, headers=resident).status_code == 404
        assert client.put(f"{root}/stock/item", json=stock, headers=owner).status_code == 200
        assert client.get(f"{root}/stock", headers=outsider).status_code == 404
        payload = {"person_id": person["id"], "event_id": "morning", "medication_id": "item", "quantity": "0.1"}
        confirm_url = f"{root}/stock-intakes"
        assert client.post(confirm_url, json=payload, headers=owner).status_code == 403
        assert client.put(f"{root}/delegation", json={"owner_can_read": True, "owner_can_mark": True},
                          headers=resident).status_code == 200
        with ThreadPoolExecutor(max_workers=2) as pool:
            responses = list(pool.map(lambda auth: client.post(confirm_url, json=payload, headers=auth), (owner, resident)))
        assert [response.status_code for response in responses] == [200, 200]
        assert all(Decimal(response.json()["quantity"]) == Decimal("0.2") for response in responses)
        assert Decimal(client.put(f"{root}/stock/item", json=stock, headers=owner).json()["quantity"]) == Decimal("0.2")
        assert client.post(confirm_url, json=payload | {"quantity": "0.2"}, headers=resident).status_code == 409
        assert client.post(confirm_url, json=payload | {"event_id": "night", "quantity": "0.3"},
                           headers=resident).status_code == 409
        assert client.get(f"{root}/stock", headers=owner).json() == client.get(f"{root}/stock", headers=resident).json()
        for mode in ("unit", "usage"):
            assert client.put(f"{root}/stock/{mode}", json=stock | {"tracking_mode": mode, "quantity": 2},
                              headers=owner).status_code == 200
            mode_payload = payload | {"medication_id": mode, "event_id": mode}
            assert client.post(confirm_url, json=mode_payload, headers=resident).status_code == 422
            result = client.post(confirm_url, json=mode_payload | {"quantity": 1}, headers=resident)
            assert result.status_code == 200
            assert Decimal(result.json()["quantity"]) == (1 if mode == "unit" else 2)


def test_person_state_stays_with_the_card_and_enforces_delegation(postgresql):
    url, engine = postgresql
    owner, resident, outsider = [headers(account(engine)[1]) for _ in range(3)]
    with TestClient(create_app(url)) as client:
        home = client.post("/v1/households", json={"name": "Home", "owner_name": "Owner"}, headers=owner).json()
        root = f"/v1/households/{home['id']}"
        person = client.post(f"{root}/people", json={"name": "Resident"}, headers=owner).json()
        card = f"{root}/people/{person['id']}"
        state = f"{card}/state"
        data = {
            "schedules": [{"id": "course", "medicationId": "item", "dosage": "1", "startDate": "2026-12-10",
                           "times": [{"time": "09:00"}]}],
            "history": [{"id": "intake", "scheduledDate": "2026-12-10", "scheduledTime": "09:00",
                         "medicationSnapshot": {"name": "Test"}, "status": "taken"}],
            "medication_names": {"item": "Test"},
        }
        payload = {"revision": 0, "data": data}
        assert client.put(state, json=payload, headers=owner).json() == {"revision": 1}
        assert client.get(state, headers=outsider).status_code == 404
        code = client.post(f"{card}/invite", headers=owner).json()["code"]
        assert client.post("/v1/household-invitations/claim", json={"code": code}, headers=resident).status_code == 200
        assert client.get(state, headers=resident).json() == {"revision": 1, "data": data}
        assert client.get(state, headers=owner).status_code == 403
        delegation = f"{root}/delegation"
        assert client.put(delegation, json={"owner_can_read": True, "owner_can_mark": True},
                          headers=resident).status_code == 200
        assert client.get(state, headers=owner).json()["data"] == data
        assert client.put(state, json=payload, headers=owner).status_code == 409
        assert client.put(state, json=payload | {"revision": 1}, headers=owner).status_code == 403
        assert client.put(state, json=payload | {"revision": 1}, headers=resident).json() == {"revision": 2}
        assert client.put(state, json=payload | {"revision": 1}, headers=resident).status_code == 409
        assert client.put(delegation, json={"owner_can_read": False, "owner_can_mark": False},
                          headers=resident).status_code == 200
        assert client.get(state, headers=owner).status_code == 403


def test_shared_dose_updates_history_and_stock_once(postgresql):
    url, engine = postgresql
    owner, resident = [headers(account(engine)[1]) for _ in range(2)]
    with TestClient(create_app(url)) as client:
        home = client.post("/v1/households", json={"name": "Home", "owner_name": "Owner"}, headers=owner).json()
        root = f"/v1/households/{home['id']}"
        person = client.post(f"{root}/people", json={"name": "Resident"}, headers=owner).json()
        card = f"{root}/people/{person['id']}"
        state = f"{card}/state"
        schedule = {"id": "course", "medicationId": "test", "dosage": "Test", "startDate": "2026-12-10",
                    "times": [{"id": "morning", "time": "09:00"}], "active": True, "days": [4],
                    "quantityPerIntake": "0.2"}
        data = {"schedules": [schedule], "history": []}
        assert client.put(state, json={"revision": 0, "data": data}, headers=owner).status_code == 200
        med = sha256(b"test").hexdigest()
        assert client.put(f"{root}/stock/{med}", json={
            "name": "Test", "unit": "ml", "tracking_mode": "precise", "quantity": "0.3"
        }, headers=owner).status_code == 200
        code = client.post(f"{card}/invite", headers=owner).json()["code"]
        assert client.post("/v1/household-invitations/claim", json={"code": code}, headers=resident).status_code == 200
        dose = {"schedule_id": "course", "time_id": "morning", "day": "2026-12-10"}
        endpoint = f"{state}/intakes"
        assert client.post(endpoint, json=dose, headers=owner).status_code == 403
        assert client.post(endpoint, json=dose | {"day": "2026-12-11"}, headers=resident).status_code == 409
        with ThreadPoolExecutor(max_workers=2) as pool:
            responses = list(pool.map(lambda _: client.post(endpoint, json=dose, headers=resident), range(2)))
        assert [response.json() for response in responses] == [{"revision": 2}, {"revision": 2}]
        assert Decimal(client.get(f"{root}/stock", headers=resident).json()[0]["quantity"]) == Decimal("0.1")
        assert client.post(endpoint, json=dose | {"day": "2026-12-17"}, headers=resident).status_code == 409
        history = client.get(state, headers=resident).json()["data"]["history"]
        assert len(history) == 1
        assert history[0]["eventId"] == "course:morning:2026-12-10"


def test_sessions_expire_and_can_be_revoked(postgresql):
    url, engine = postgresql
    _, token = account(engine)
    _, expired = account(engine, lifetime=timedelta(seconds=-1))

    with Session(engine) as db:
        assert db.get(AccessSession, token) is None
        assert db.get(AccessSession, token_digest(token)) is not None

    with TestClient(create_app(url)) as api:
        assert api.get("/v1/profiles").status_code == 401
        assert api.get("/v1/profiles", headers=headers("invalid")).status_code == 401
        assert api.get("/v1/profiles", headers=headers(expired)).status_code == 401
        assert api.get("/v1/profiles", headers=headers(token)).status_code == 200
        assert api.delete("/v1/session", headers=headers(token)).status_code == 204
        assert api.get("/v1/profiles", headers=headers(token)).status_code == 401


def test_health_checks_and_migration_match_models(postgresql):
    url, engine = postgresql
    with engine.connect() as db:
        assert compare_metadata(MigrationContext.configure(db), Base.metadata) == []
    with TestClient(create_app(url)) as api:
        for path in ("/health/live", "/health/ready"):
            response = api.get(path)
            assert response.status_code == 200
            assert response.json() == {"status": "ok"}


def test_google_login_proof_nonce_replay_and_stable_identity(postgresql, monkeypatch):
    url, engine = postgresql
    monkeypatch.setenv("GOOGLE_OAUTH_CLIENT_ID", "google-server-test")
    claims = {"sub": "verified-user", "email": "same@example.test"}

    def verify(token, request, audience):
        assert audience == "google-server-test"
        assert token == "provider-token"
        return claims

    monkeypatch.setattr(federated.id_token, "verify_oauth2_token", verify)
    path = "/v1/auth/google"
    with TestClient(create_app(url)) as api:
        expired = api.post(path + "/start").json()
        with engine.begin() as db:
            db.execute(update(LoginChallenge).values(expires_at=func.now()))
        assert api.post(path + "/exchange", json={
            "state": expired["state"], "proof": expired["proof"], "credential": "provider-token",
        }).status_code == 401
        start = api.post(path + "/start").json()
        assert start["client_id"] == "google-server-test"
        claims["nonce"] = start["state"]
        payload = {"state": start["state"], "proof": start["proof"], "credential": "provider-token"}
        assert api.post(path + "/exchange", json={**payload, "proof": "x" * 43}).status_code == 401
        first = api.post(path + "/exchange", json=payload)
        assert first.status_code == 200
        assert first.headers["Cache-Control"] == "no-store"
        first_user = api.get("/v1/me", headers=headers(first.json()["access_token"])).json()
        assert api.post(path + "/exchange", json=payload).status_code == 401

        next_login = api.post(path + "/start").json()
        payload.update(state=next_login["state"], proof=next_login["proof"])
        assert api.post(path + "/exchange", json=payload).status_code == 401

        valid = api.post(path + "/start").json()
        claims["nonce"] = valid["state"]
        again = api.post(path + "/exchange", json={**valid, "credential": "provider-token", "authorization_url": None})
        assert again.status_code == 422
        second = api.post(path + "/exchange", json={
            "state": valid["state"], "proof": valid["proof"], "credential": "provider-token",
        })
        assert second.status_code == 200
        assert api.get("/v1/me", headers=headers(second.json()["access_token"])).json() == first_user


def test_yandex_main_callback_is_opt_in_and_keeps_existing_callback(postgresql, monkeypatch):
    from urllib.parse import parse_qs, urlparse

    url, _ = postgresql
    monkeypatch.setenv("YANDEX_OAUTH_CLIENT_ID", "yandex-test")
    monkeypatch.setenv("YANDEX_OAUTH_REDIRECT_URI", "https://tracker.example.test/oauth/yandex/callback")
    monkeypatch.delenv("YANDEX_OAUTH_MAIN_REDIRECT_URI", raising=False)
    path = "/v1/auth/yandex/start"
    with TestClient(create_app(url)) as api:
        assert api.post(path + "?flow=main").status_code == 503
        monkeypatch.setenv("YANDEX_OAUTH_MAIN_REDIRECT_URI", "https://tracker.example.test/oauth/yandex/main/callback")
        for mode, suffix in (("default", "callback"), ("main", "main/callback")):
            response = api.post(path + f"?flow={mode}")
            assert response.status_code == 200
            query = parse_qs(urlparse(response.json()["authorization_url"]).query)
            assert query["redirect_uri"] == [f"https://tracker.example.test/oauth/yandex/{suffix}"]
            assert query["code_challenge_method"] == ["S256"]


def test_yandex_pkce_audience_and_separate_provider_accounts(postgresql, monkeypatch):
    from urllib.parse import parse_qs, urlparse
    from base64 import urlsafe_b64encode
    from hashlib import sha256

    import httpx

    url, _ = postgresql
    monkeypatch.setenv("YANDEX_OAUTH_CLIENT_ID", "yandex-test")
    monkeypatch.setenv("YANDEX_OAUTH_REDIRECT_URI", "https://tracker.example.test/yandex")
    monkeypatch.setenv("GOOGLE_OAUTH_CLIENT_ID", "google-test")
    google_claims = {"sub": "shared-subject", "email": "same@example.test"}
    monkeypatch.setattr(federated.id_token, "verify_oauth2_token", lambda *args: google_claims)
    returned_client = "other-client"

    class YandexClient:
        def __init__(self, **kwargs):
            pass

        def __enter__(self):
            return self

        def __exit__(self, *args):
            pass

        def post(self, url, *, data):
            assert url == "https://oauth.yandex.ru/token"
            assert data["code_verifier"] == auth["proof"]
            return httpx.Response(200, json={"access_token": "synthetic-provider-token"},
                                  request=httpx.Request("POST", url))

        def get(self, url, *, params, headers):
            assert url == "https://login.yandex.ru/info"
            assert headers["Authorization"] == "OAuth synthetic-provider-token"
            return httpx.Response(200, json={"id": "shared-subject", "client_id": returned_client,
                                            "default_email": "same@example.test"},
                                  request=httpx.Request("GET", url))

    with TestClient(create_app(url)) as api:
        google = api.post("/v1/auth/google/start").json()
        google_claims["nonce"] = google["state"]
        first = api.post("/v1/auth/google/exchange", json={
            "state": google["state"], "proof": google["proof"], "credential": "test",
        })
        first_user = api.get("/v1/me", headers=headers(first.json()["access_token"])).json()
        # Replace only the federated module's outbound HTTP client.
        monkeypatch.setattr(federated, "httpx", type("Outbound", (), {
            "Client": YandexClient, "RequestError": httpx.RequestError, "HTTPStatusError": httpx.HTTPStatusError,
        }))
        auth = api.post("/v1/auth/yandex/start").json()
        query = parse_qs(urlparse(auth["authorization_url"]).query)
        expected = urlsafe_b64encode(sha256(auth["proof"].encode()).digest()).decode().rstrip("=")
        assert query["code_challenge"] == [expected]
        assert query["state"] == [auth["state"]]
        payload = {"state": auth["state"], "proof": auth["proof"], "credential": "yandex-code"}
        assert api.post("/v1/auth/yandex/exchange", json=payload).status_code == 401
        returned_client = "yandex-test"
        auth = api.post("/v1/auth/yandex/start").json()
        success = api.post("/v1/auth/yandex/exchange", json={
            "state": auth["state"], "proof": auth["proof"], "credential": "yandex-code",
        })
        assert success.status_code == 200
        second_user = api.get("/v1/me", headers=headers(success.json()["access_token"])).json()
        assert first_user != second_user
