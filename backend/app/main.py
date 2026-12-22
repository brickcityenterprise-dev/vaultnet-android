import hashlib
import logging
import mimetypes
import os
import re
import uuid
from datetime import datetime, timedelta, timezone
from pathlib import Path

import jwt
from argon2 import PasswordHasher
from argon2.exceptions import InvalidHashError, VerificationError, VerifyMismatchError
from fastapi import Depends, FastAPI, File, HTTPException, UploadFile, status
from fastapi.responses import FileResponse, Response
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from dotenv import load_dotenv
from pydantic import BaseModel, ConfigDict, Field, field_validator
from sqlalchemy import BigInteger, DateTime, ForeignKey, String, create_engine, select
from sqlalchemy.exc import IntegrityError
from sqlalchemy.orm import DeclarativeBase, Mapped, Session, mapped_column, sessionmaker


logger = logging.getLogger("vaultnet")
load_dotenv(Path(__file__).resolve().parents[1] / ".env")
JWT_SECRET = os.environ.get("JWT_SECRET", "")
if len(JWT_SECRET.encode("utf-8")) < 32:
    raise RuntimeError("JWT_SECRET must be set to at least 32 bytes before starting VaultNet.")

TOKEN_TTL_SECONDS = int(os.environ.get("TOKEN_TTL_SECONDS", "900"))
if not 60 <= TOKEN_TTL_SECONDS <= 86400:
    raise RuntimeError("TOKEN_TTL_SECONDS must be between 60 and 86400.")

MAX_UPLOAD_BYTES = int(os.environ.get("MAX_UPLOAD_BYTES", str(100 * 1024 * 1024)))
if MAX_UPLOAD_BYTES < 1:
    raise RuntimeError("MAX_UPLOAD_BYTES must be positive.")

DATABASE_URL = os.environ.get("DATABASE_URL", "sqlite:///./vaultnet.db")
STORAGE_ROOT = Path(os.environ.get("STORAGE_ROOT", "./storage")).resolve()
STORAGE_ROOT.mkdir(parents=True, exist_ok=True)

engine_options = {"pool_pre_ping": True}
if DATABASE_URL.startswith("sqlite"):
    engine_options["connect_args"] = {"check_same_thread": False}
engine = create_engine(DATABASE_URL, **engine_options)
SessionLocal = sessionmaker(bind=engine, autoflush=False, expire_on_commit=False)


class Base(DeclarativeBase):
    pass


class User(Base):
    __tablename__ = "users"

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=lambda: str(uuid.uuid4()))
    email: Mapped[str] = mapped_column(String(320), unique=True, index=True)
    password_hash: Mapped[str] = mapped_column(String(255))
    created_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), default=lambda: datetime.now(timezone.utc)
    )


class StoredFile(Base):
    __tablename__ = "stored_files"

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=lambda: str(uuid.uuid4()))
    user_id: Mapped[str] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), index=True)
    filename: Mapped[str] = mapped_column(String(255))
    content_type: Mapped[str] = mapped_column(String(255))
    size_bytes: Mapped[int] = mapped_column(BigInteger)
    sha256: Mapped[str] = mapped_column(String(64))
    created_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), default=lambda: datetime.now(timezone.utc)
    )


Base.metadata.create_all(engine)

password_hasher = PasswordHasher()
dummy_password_hash = password_hasher.hash("not-a-real-vaultnet-account")
bearer_scheme = HTTPBearer(auto_error=False)
app = FastAPI(
    title="VaultNet API",
    version="1.0.0",
    max_body_size=MAX_UPLOAD_BYTES + 1024 * 1024,
)


class Credentials(BaseModel):
    email: str = Field(min_length=3, max_length=320)
    password: str = Field(min_length=12, max_length=128)

    @field_validator("email")
    @classmethod
    def normalize_email(cls, value: str) -> str:
        normalized = value.strip().lower()
        if not re.fullmatch(r"[^@\s]{1,64}@[^@\s]{1,255}\.[^@\s]{2,}", normalized):
            raise ValueError("A valid email address is required.")
        return normalized


class UserResponse(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    id: str
    email: str
    created_at: datetime


class TokenResponse(BaseModel):
    access_token: str
    token_type: str = "bearer"
    expires_in: int


class FileResponseModel(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    id: str
    filename: str
    content_type: str
    size_bytes: int
    sha256: str
    created_at: datetime


def get_db():
    db = SessionLocal()
    try:
        yield db
    finally:
        db.close()


def get_current_user(
    credentials: HTTPAuthorizationCredentials | None = Depends(bearer_scheme),
    db: Session = Depends(get_db),
) -> User:
    unauthorized = HTTPException(
        status_code=status.HTTP_401_UNAUTHORIZED,
        detail="Authentication required.",
        headers={"WWW-Authenticate": "Bearer"},
    )
    if credentials is None or credentials.scheme.lower() != "bearer":
        raise unauthorized
    try:
        claims = jwt.decode(
            credentials.credentials,
            JWT_SECRET,
            algorithms=["HS256"],
            options={"require": ["exp", "sub"]},
        )
        user_id = str(uuid.UUID(claims["sub"]))
    except (jwt.InvalidTokenError, ValueError, KeyError, TypeError):
        raise unauthorized
    user = db.get(User, user_id)
    if user is None:
        raise unauthorized
    return user


def issue_token(user: User) -> TokenResponse:
    now = datetime.now(timezone.utc)
    token = jwt.encode(
        {
            "sub": user.id,
            "iat": now,
            "exp": now + timedelta(seconds=TOKEN_TTL_SECONDS),
        },
        JWT_SECRET,
        algorithm="HS256",
    )
    return TokenResponse(access_token=token, expires_in=TOKEN_TTL_SECONDS)


def user_file_path(user_id: str, file_id: str) -> Path:
    return STORAGE_ROOT / user_id / f"{file_id}.blob"


def clean_filename(filename: str | None) -> str:
    name = Path((filename or "").replace("\\", "/")).name
    name = "".join(character for character in name if character.isprintable()).strip()
    if name in {"", ".", ".."}:
        return "upload"
    return name[:255]


def authenticate(email: str, password: str, db: Session) -> User:
    user = db.scalar(select(User).where(User.email == email))
    candidate_hash = user.password_hash if user else dummy_password_hash
    try:
        valid = password_hasher.verify(candidate_hash, password)
    except (VerifyMismatchError, VerificationError, InvalidHashError):
        valid = False
    if not valid or user is None:
        raise HTTPException(
            status_code=status.HTTP_401_UNAUTHORIZED,
            detail="Email or password is incorrect.",
            headers={"WWW-Authenticate": "Bearer"},
        )
    if password_hasher.check_needs_rehash(user.password_hash):
        user.password_hash = password_hasher.hash(password)
        db.commit()
    return user


@app.get("/health")
def health():
    return {"status": "ok"}


@app.post("/api/v1/auth/register", response_model=UserResponse, status_code=status.HTTP_201_CREATED)
def register(payload: Credentials, db: Session = Depends(get_db)):
    user = User(email=payload.email, password_hash=password_hasher.hash(payload.password))
    db.add(user)
    try:
        db.commit()
        db.refresh(user)
    except IntegrityError:
        db.rollback()
        raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail="Account already exists.")
    return user


@app.post("/api/v1/auth/login", response_model=TokenResponse)
def login(payload: Credentials, db: Session = Depends(get_db)):
    return issue_token(authenticate(payload.email, payload.password, db))


@app.get("/api/v1/auth/me", response_model=UserResponse)
def current_account(user: User = Depends(get_current_user)):
    return user


@app.get("/api/v1/storage/files")
def list_files(
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
):
    files = db.scalars(
        select(StoredFile).where(StoredFile.user_id == user.id).order_by(StoredFile.created_at.desc())
    ).all()
    return {"files": [FileResponseModel.model_validate(item).model_dump(mode="json") for item in files]}


@app.post(
    "/api/v1/storage/files",
    response_model=FileResponseModel,
    status_code=status.HTTP_201_CREATED,
)
def upload_file(
    file: UploadFile = File(...),
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
):
    record_id = str(uuid.uuid4())
    filename = clean_filename(file.filename)
    user_dir = STORAGE_ROOT / user.id
    user_dir.mkdir(mode=0o700, parents=True, exist_ok=True)
    try:
        os.chmod(user_dir, 0o700)
    except OSError:
        logger.exception("Could not set private permissions on a user storage directory")
        raise HTTPException(status_code=500, detail="Storage is unavailable.")

    path = user_file_path(user.id, record_id)
    digest = hashlib.sha256()
    size = 0
    try:
        descriptor = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
        with os.fdopen(descriptor, "wb") as target:
            while chunk := file.file.read(1024 * 1024):
                size += len(chunk)
                if size > MAX_UPLOAD_BYTES:
                    raise HTTPException(
                        status_code=status.HTTP_413_CONTENT_TOO_LARGE,
                        detail=f"File exceeds the {MAX_UPLOAD_BYTES}-byte upload limit.",
                    )
                digest.update(chunk)
                target.write(chunk)
        guessed_type = mimetypes.guess_type(filename)[0] or "application/octet-stream"
        record = StoredFile(
            id=record_id,
            user_id=user.id,
            filename=filename,
            content_type=guessed_type,
            size_bytes=size,
            sha256=digest.hexdigest(),
        )
        db.add(record)
        db.commit()
        db.refresh(record)
        return record
    except HTTPException:
        path.unlink(missing_ok=True)
        raise
    except Exception:
        db.rollback()
        path.unlink(missing_ok=True)
        logger.exception("Cloud upload failed")
        raise HTTPException(status_code=500, detail="Upload could not be saved.")


@app.get("/api/v1/storage/files/{file_id}/download")
def download_file(
    file_id: str,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
):
    try:
        normalized_id = str(uuid.UUID(file_id))
    except ValueError:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="File not found.")
    record = db.scalar(
        select(StoredFile).where(StoredFile.id == normalized_id, StoredFile.user_id == user.id)
    )
    if record is None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="File not found.")
    path = user_file_path(user.id, record.id)
    if not path.is_file():
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="File data is unavailable.")
    return FileResponse(
        path,
        media_type=record.content_type,
        filename=record.filename,
        headers={"X-Content-Type-Options": "nosniff"},
    )


@app.delete("/api/v1/storage/files/{file_id}", status_code=status.HTTP_204_NO_CONTENT)
def delete_file(
    file_id: str,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
):
    try:
        normalized_id = str(uuid.UUID(file_id))
    except ValueError:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="File not found.")
    record = db.scalar(
        select(StoredFile).where(StoredFile.id == normalized_id, StoredFile.user_id == user.id)
    )
    if record is None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="File not found.")

    path = user_file_path(user.id, record.id)
    trash_path = path.with_name(f"{record.id}.{uuid.uuid4()}.trash")
    moved = False
    if path.exists():
        os.replace(path, trash_path)
        moved = True
    try:
        db.delete(record)
        db.commit()
    except Exception:
        db.rollback()
        if moved:
            os.replace(trash_path, path)
        raise HTTPException(status_code=500, detail="File could not be deleted.")
    if moved:
        try:
            trash_path.unlink(missing_ok=True)
        except OSError:
            logger.exception("Deleted file left a temporary storage object")
    return Response(status_code=status.HTTP_204_NO_CONTENT)
