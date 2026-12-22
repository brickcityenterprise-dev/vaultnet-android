#!/usr/bin/env python3
import getpass
import json
import os
import re
import secrets
import shutil
import subprocess
import sys
from datetime import datetime
from pathlib import Path
from urllib.parse import urlsplit


ROOT = Path(__file__).resolve().parents[1]
BACKEND = ROOT / "backend"
BACKEND_ENV = BACKEND / ".env"
ROOT_ENV = ROOT / ".env"
VENV = BACKEND / ".venv"
MAX_UPLOAD_DEFAULT = 100 * 1024 * 1024


def ask(prompt, default=""):
    suffix = f" [{default}]" if default else ""
    value = input(f"{prompt}{suffix}: ").strip()
    return value or default


def yes_no(prompt, default=False):
    hint = "Y/n" if default else "y/N"
    answer = input(f"{prompt} ({hint}): ").strip().lower()
    if not answer:
        return default
    return answer in {"y", "yes"}


def choose(prompt, options, default):
    print(prompt)
    for key, label in options:
        marker = " (recommended)" if key == default else ""
        print(f"  {key}. {label}{marker}")
    while True:
        answer = input(f"Choose [{default}]: ").strip() or default
        if any(answer == key for key, _ in options):
            return answer
        print("Enter one of the listed numbers.")


def read_env(path):
    values = {}
    if not path.exists():
        return values
    for line in path.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        value = value.strip()
        if value.startswith('"'):
            try:
                value = json.loads(value)
            except json.JSONDecodeError:
                pass
        values[key.strip()] = value
    return values


def write_env(path, values):
    path.parent.mkdir(parents=True, exist_ok=True)
    content = "".join(f"{key}={json.dumps(str(value))}\n" for key, value in values.items())
    path.touch(mode=0o600, exist_ok=True)
    os.chmod(path, 0o600)
    descriptor = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(descriptor, "w", encoding="utf-8") as file:
        file.write(content)
    os.chmod(path, 0o600)


def backup_file(path):
    if not path.exists():
        return
    timestamp = datetime.now().strftime("%Y%m%d-%H%M%S")
    backup = path.with_name(f"{path.name}.backup-{timestamp}")
    shutil.copy2(path, backup)
    os.chmod(backup, 0o600)
    print(f"Saved previous settings to {backup.relative_to(ROOT)}")


def database_configuration():
    choice = choose(
        "Choose the database for this setup:",
        [
            ("1", "SQLite database file (local development)"),
            ("2", "Create a local PostgreSQL database with Docker Compose"),
            ("3", "Connect to an existing PostgreSQL database"),
        ],
        "1",
    )
    if choice == "1":
        database_path = (BACKEND / "vaultnet.db").resolve()
        database_path.parent.mkdir(parents=True, exist_ok=True)
        return f"sqlite:///{database_path}", None
    if choice == "2":
        root_values = read_env(ROOT_ENV)
        postgres_password = root_values.get("POSTGRES_PASSWORD") or secrets.token_hex(32)
        root_values["POSTGRES_PASSWORD"] = postgres_password
        write_env(ROOT_ENV, root_values)
        return "postgresql+psycopg://vaultnet@postgres:5432/vaultnet", postgres_password

    while True:
        database_url = getpass.getpass(
            "PostgreSQL SQLAlchemy URL (input hidden; password must be URL-encoded): "
        ).strip()
        parsed = urlsplit(database_url)
        if parsed.scheme in {"postgres", "postgresql", "postgresql+psycopg"} and parsed.hostname:
            if parsed.scheme != "postgresql+psycopg":
                database_url = "postgresql+psycopg" + database_url[database_url.index(":"):]
            return database_url, None
        print("Enter a PostgreSQL URL with a hostname.")


def configure():
    existing = read_env(BACKEND_ENV)
    if existing and not yes_no("Existing backend settings found. Reconfigure them?", False):
        return existing, read_env(ROOT_ENV)
    if existing:
        backup_file(BACKEND_ENV)
        backup_file(ROOT_ENV)

    database_url, postgres_password = database_configuration()
    root_values = read_env(ROOT_ENV)
    if postgres_password:
        default_host = root_values.get("PUBLIC_HOST", "")
        default_url = f"https://{default_host}" if default_host else ""
        public_url = ask("Public HTTPS URL for automatic Caddy TLS (optional)", default_url)
        if public_url:
            parsed = urlsplit(public_url)
            if (parsed.scheme != "https" or not parsed.hostname or parsed.username
                    or parsed.password or parsed.path not in {"", "/"}
                    or parsed.query or parsed.fragment):
                raise ValueError("Enter an HTTPS origin such as https://files.example.com.")
            acme_email = ask("Email for TLS certificate notices", root_values.get("ACME_EMAIL", ""))
            if not re.fullmatch(r"[^@\s]+@[^@\s]+\.[^@\s]+", acme_email):
                raise ValueError("A valid contact email is required when enabling Caddy TLS.")
            root_values["PUBLIC_HOST"] = parsed.hostname
            root_values["ACME_EMAIL"] = acme_email
        else:
            root_values.pop("PUBLIC_HOST", None)
            root_values.pop("ACME_EMAIL", None)
        root_values["POSTGRES_PASSWORD"] = postgres_password
        write_env(ROOT_ENV, root_values)
    old_secret = existing.get("JWT_SECRET", "")
    if old_secret and not yes_no("Rotate the JWT signing key? This signs out all active sessions.", False):
        jwt_secret = old_secret
    else:
        jwt_secret = secrets.token_hex(32)

    max_upload_text = ask("Maximum upload size in MiB", str(MAX_UPLOAD_DEFAULT // (1024 * 1024)))
    try:
        max_upload = int(max_upload_text) * 1024 * 1024
        if max_upload < 1:
            raise ValueError
    except ValueError:
        raise ValueError("Maximum upload size must be a positive whole number of MiB.")

    if postgres_password:
        storage_root = Path("/data")
    else:
        storage_root = (BACKEND / "storage").resolve()
        custom_storage = ask("Local storage directory", str(storage_root))
        storage_root = Path(custom_storage).expanduser().resolve()
        storage_root.mkdir(parents=True, exist_ok=True)

    backend_values = {
        "DATABASE_URL": database_url,
        "STORAGE_ROOT": str(storage_root),
        "JWT_SECRET": jwt_secret,
        "TOKEN_TTL_SECONDS": "900",
        "MAX_UPLOAD_BYTES": str(max_upload),
    }
    write_env(BACKEND_ENV, backend_values)
    print(f"Backend settings saved to {BACKEND_ENV.relative_to(ROOT)} with owner-only permissions.")
    if postgres_password:
        print(f"PostgreSQL password saved to {ROOT_ENV.relative_to(ROOT)} with owner-only permissions.")
    return backend_values, read_env(ROOT_ENV)


def ensure_venv():
    if not VENV.exists():
        subprocess.run([sys.executable, "-m", "venv", str(VENV)], check=True)
    if os.name == "nt":
        return VENV / "Scripts" / "python.exe", VENV / "Scripts" / "pip.exe"
    return VENV / "bin" / "python", VENV / "bin" / "pip"


def install_python_dependencies():
    _, pip = ensure_venv()
    subprocess.run([str(pip), "install", "-r", str(BACKEND / "requirements-dev.txt")],
                   cwd=ROOT, check=True)
    return VENV / ("Scripts/pytest.exe" if os.name == "nt" else "bin/pytest")


def run_tests(pytest):
    subprocess.run([str(pytest), "-q"], cwd=BACKEND, check=True)


def start_local_backend():
    python, pip = ensure_venv()
    probe = subprocess.run(
        [str(python), "-c", "import dotenv, fastapi, uvicorn"],
        cwd=BACKEND,
        check=False,
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
    )
    if probe.returncode:
        subprocess.run(
            [str(pip), "install", "-r", str(BACKEND / "requirements.txt")],
            cwd=ROOT,
            check=True,
        )
    print("Starting the local API at http://127.0.0.1:8000 (press Ctrl+C to stop).")
    subprocess.run(
        [str(python), "-m", "uvicorn", "app.main:app", "--host", "127.0.0.1", "--port", "8000"],
        cwd=BACKEND,
        check=True,
    )


def docker_is_ready():
    if not shutil.which("docker"):
        print("Docker is not installed. Install Docker Desktop/Engine, then rerun the wizard.")
        return False
    result = subprocess.run(
        ["docker", "info"],
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
        check=False,
    )
    if result.returncode != 0:
        print("Docker is installed but its daemon is not running. Start Docker, then rerun the wizard.")
        return False
    return True


def start_compose(tls_enabled):
    if not docker_is_ready():
        return
    command = ["docker", "compose"]
    if tls_enabled:
        command.extend(["--profile", "tls"])
    command.extend(["up", "-d", "--build"])
    result = subprocess.run(
        command,
        cwd=ROOT,
        check=False,
    )
    if result.returncode:
        print("Docker Compose could not start the database and API; see its output above.")
        return
    print("Local PostgreSQL and API are running. The API is bound to 127.0.0.1:8000.")


def android_sdk_path():
    candidates = [
        os.environ.get("ANDROID_HOME"),
        os.environ.get("ANDROID_SDK_ROOT"),
        str(Path.home() / "Android" / "Sdk"),
        str(Path.home() / "android-sdk"),
        "/usr/lib/android-sdk",
    ]
    for candidate in candidates:
        if not candidate:
            continue
        sdk = Path(candidate)
        if (sdk / "platforms" / "android-34" / "android.jar").is_file():
            return sdk
    return None


def build_apk():
    java_candidates = []
    java_home = os.environ.get("JAVA_HOME")
    if java_home:
        java_candidates.append(str(Path(java_home) / "bin" / "java"))
    active_java = shutil.which("java")
    if active_java:
        java_candidates.append(active_java)
    java_candidates.extend([
        "/usr/lib/jvm/java-17-openjdk-amd64/bin/java",
        "/usr/lib/jvm/temurin-17-jdk-amd64/bin/java",
    ])
    java = None
    for candidate in java_candidates:
        if not Path(candidate).is_file():
            continue
        version = subprocess.run(
            [candidate, "-version"],
            text=True,
            capture_output=True,
            check=False,
        )
        if "17." in version.stderr:
            java = candidate
            break
    if java is None:
        print("JDK 17 is required. Install it, then rerun the build from the repository root.")
        return
    sdk = android_sdk_path()
    if sdk is None:
        print("Android SDK platform 34 was not found. Install SDK platform 34 and Build Tools 34.0.0.")
        print("Then set ANDROID_HOME (or ANDROID_SDK_ROOT) and run: ./gradlew assembleDebug")
        return
    if not (sdk / "build-tools" / "34.0.0").is_dir():
        print("Android Build Tools 34.0.0 were not found. Install them, then rerun the build.")
        return
    environment = os.environ.copy()
    environment["JAVA_HOME"] = str(Path(java).parent.parent)
    environment["PATH"] = str(Path(java).parent) + os.pathsep + environment.get("PATH", "")
    environment["ANDROID_HOME"] = str(sdk)
    environment["ANDROID_SDK_ROOT"] = str(sdk)
    if os.name == "nt":
        command = ["cmd.exe", "/c", "gradlew.bat", "assembleDebug"]
    else:
        command = ["./gradlew", "assembleDebug"]
    result = subprocess.run(
        command,
        cwd=ROOT,
        env=environment,
        check=False,
    )
    if result.returncode == 0:
        print(f"APK created at {ROOT / 'app/build/outputs/apk/debug/app-debug.apk'}")
    else:
        print("Gradle could not build the APK; review the error output above.")


def main():
    print("VaultNet setup wizard")
    print("This configures a development backend; it does not deploy public infrastructure.")
    backend_values, root_values = configure()

    if yes_no("Install backend dependencies in backend/.venv?", True):
        pytest = install_python_dependencies()
        if yes_no("Run backend tests now?", True):
            run_tests(pytest)

    if yes_no("Build the Android debug APK now?", True):
        build_apk()

    if yes_no("Start the backend now?", False):
        if backend_values["DATABASE_URL"].startswith("postgresql+psycopg://vaultnet@postgres:5432/vaultnet"):
            public_host = root_values.get("PUBLIC_HOST")
            use_tls = bool(public_host) and yes_no(
                f"Expose the API at https://{public_host} using Caddy?", True
            )
            if use_tls:
                print("Ensure DNS points to this server and inbound ports 80 and 443 are open.")
            start_compose(use_tls)
        else:
            start_local_backend()

    public_host = root_values.get("PUBLIC_HOST")
    default_public_url = f"https://{public_host}" if public_host else ""
    public_url = ask("Public HTTPS API URL for the Android app (optional)", default_public_url)
    if public_url:
        parsed = urlsplit(public_url)
        if parsed.scheme != "https" or not parsed.hostname:
            print("The Android app requires a public HTTPS URL with a trusted certificate.")
        else:
            print(f"Enter {public_url.rstrip('/')} in the app's Server setting.")

    print("Setup complete. For Android access, expose the API through trusted HTTPS; "
          "the local development server is not public.")


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, subprocess.CalledProcessError) as error:
        print(f"Setup stopped: {error}", file=sys.stderr)
        sys.exit(1)
