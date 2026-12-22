import importlib
import secrets
import sys
from pathlib import Path

import pytest
from fastapi.testclient import TestClient

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))


@pytest.fixture
def client(tmp_path, monkeypatch):
    monkeypatch.setenv("JWT_SECRET", secrets.token_hex(32))
    monkeypatch.setenv("DATABASE_URL", f"sqlite:///{tmp_path / 'vaultnet.db'}")
    monkeypatch.setenv("STORAGE_ROOT", str(tmp_path / "objects"))
    monkeypatch.setenv("MAX_UPLOAD_BYTES", "128")
    sys.modules.pop("app.main", None)
    module = importlib.import_module("app.main")
    with TestClient(module.app) as test_client:
        yield test_client


def register_and_login(client, email):
    credentials = {"email": email, "password": "a-long-test-password"}
    response = client.post("/api/v1/auth/register", json=credentials)
    assert response.status_code == 201
    response = client.post("/api/v1/auth/login", json=credentials)
    assert response.status_code == 200
    return response.json()["access_token"]


def test_upload_requires_auth_and_is_scoped_to_account(client):
    unauthorized = client.post(
        "/api/v1/storage/files",
        files={"file": ("note.txt", b"private payload", "text/plain")},
    )
    assert unauthorized.status_code == 401

    alice = register_and_login(client, "alice@example.test")
    bob = register_and_login(client, "bob@example.test")
    alice_headers = {"Authorization": f"Bearer {alice}"}
    bob_headers = {"Authorization": f"Bearer {bob}"}

    uploaded = client.post(
        "/api/v1/storage/files",
        headers=alice_headers,
        files={"file": ("note.txt", b"private payload", "text/plain")},
    )
    assert uploaded.status_code == 201
    item = uploaded.json()
    assert item["filename"] == "note.txt"
    assert item["size_bytes"] == len(b"private payload")

    listing = client.get("/api/v1/storage/files", headers=alice_headers)
    assert [entry["id"] for entry in listing.json()["files"]] == [item["id"]]
    assert client.get(
        f"/api/v1/storage/files/{item['id']}/download",
        headers=alice_headers,
    ).content == b"private payload"
    assert client.get(
        f"/api/v1/storage/files/{item['id']}/download",
        headers=bob_headers,
    ).status_code == 404
    assert client.delete(
        f"/api/v1/storage/files/{item['id']}",
        headers=bob_headers,
    ).status_code == 404
    assert client.delete(
        f"/api/v1/storage/files/{item['id']}",
        headers=alice_headers,
    ).status_code == 204


def test_upload_limit_and_duplicate_registration(client):
    register_and_login(client, "alice@example.test")
    duplicate = client.post(
        "/api/v1/auth/register",
        json={"email": "alice@example.test", "password": "a-long-test-password"},
    )
    assert duplicate.status_code == 409

    token = client.post(
        "/api/v1/auth/login",
        json={"email": "alice@example.test", "password": "a-long-test-password"},
    ).json()["access_token"]
    too_large = client.post(
        "/api/v1/storage/files",
        headers={"Authorization": f"Bearer {token}"},
        files={"file": ("large.bin", b"x" * 129, "application/octet-stream")},
    )
    assert too_large.status_code == 413
    oversized_request = client.post(
        "/api/v1/storage/files",
        headers={"Authorization": f"Bearer {token}"},
        files={"file": ("large.bin", b"x" * (2 * 1024 * 1024), "application/octet-stream")},
    )
    assert oversized_request.status_code == 413
    assert client.get(
        "/api/v1/storage/files",
        headers={"Authorization": f"Bearer {token}"},
    ).json()["files"] == []
