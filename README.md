# VaultNet

VaultNet is a cloud-storage client with a self-hosted FastAPI backend. Accounts
are authenticated with short-lived bearer tokens, and each account's files are
stored separately on the backend's local filesystem.

## What works in this version

- Create an account and sign in from the Android app.
- Upload files from Android's system file picker.
- List, download, and delete files belonging to the signed-in account.
- Enforce a configurable upload-size limit on the backend.
- Store file metadata in SQLAlchemy-supported SQLite or PostgreSQL databases.

The backend currently stores files on one server. It does not shard data across
hosting nodes, perform background node hosting, pay rewards, or provide
end-to-end encryption. The network metrics and payout code in the supplied
blueprint are not implemented as live features.

## Run the setup wizard

From the repository root:

```sh
python3 scripts/setup.py
```

The wizard configures SQLite or PostgreSQL, generates a JWT signing secret,
creates private local storage directories, optionally installs backend
dependencies and runs tests, and checks whether the Android SDK is ready for an
APK build. It can start the local API or a PostgreSQL-backed Docker Compose
stack. With the Docker option, you can provide a public hostname and the wizard
can enable Caddy's automatic TLS. The hostname must already point to your
server, and inbound ports 80 and 443 must be reachable. The wizard cannot
create a cloud account or DNS record.

## Run the backend manually

Use Python 3.11 or newer:

```sh
cd backend
python3 -m venv .venv
. .venv/bin/activate
pip install -r requirements.txt
export JWT_SECRET="$(openssl rand -hex 32)"
export DATABASE_URL="sqlite:///./vaultnet.db"
export STORAGE_ROOT="$PWD/storage"
uvicorn app.main:app --host 127.0.0.1 --port 8000
```

The API is available at `http://127.0.0.1:8000` for local command-line
development. Keep this development server bound to localhost. For PostgreSQL
with Docker Compose, run the wizard and select its Docker option. The API binds
to localhost by default; enabling Caddy exposes HTTPS on ports 80 and 443.

The Android app requires an HTTPS URL with a certificate trusted by the
device. Put the backend behind a TLS reverse proxy before connecting a device.
Configure that HTTPS base URL in the app's **Server** setting.

The server creates its tables on startup. Set `MAX_UPLOAD_BYTES` to change the
default 100 MiB per-file limit. `backend/.env.example` lists supported
environment variables; it is a template and is not loaded automatically.

Run the API tests with `cd backend && .venv/bin/pytest -q` after installing
`backend/requirements-dev.txt`.

## API

- `POST /api/v1/auth/register` — create an account; passwords must be at least
  12 characters.
- `POST /api/v1/auth/login` — obtain a 15-minute bearer token.
- `GET /api/v1/auth/me` — inspect the authenticated account.
- `GET /api/v1/storage/files` — list only the authenticated account's files.
- `POST /api/v1/storage/files` — upload one multipart field named `file`.
- `GET /api/v1/storage/files/{id}/download` — download an owned file.
- `DELETE /api/v1/storage/files/{id}` — delete an owned file.

All storage routes require `Authorization: Bearer <token>`. The Android app
keeps tokens only in memory and requires a new sign-in after the app process
restarts.

## Production requirements

This is a functional first backend, not a production deployment recipe. Before
public launch, add database migrations, email verification and account
recovery, login rate limiting, operational monitoring, encrypted storage
volumes and backups, and a documented retention policy. Use HTTPS at the
reverse proxy and keep `JWT_SECRET`, database credentials, and storage paths in
deployment secrets. Do not expose the development server directly to the
internet.

## Build the Android APK

Use JDK 17 and Android SDK platform 34:

```sh
./gradlew assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`.
