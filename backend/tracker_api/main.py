import json
from collections.abc import Iterator
from contextlib import asynccontextmanager
from datetime import datetime, timezone
from typing import Annotated
from uuid import UUID

from fastapi import Depends, FastAPI, HTTPException, Request, Response
from fastapi.exception_handlers import request_validation_exception_handler
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from pydantic import BaseModel, ConfigDict, Field, StringConstraints, field_validator
from sqlalchemy import select, text
from sqlalchemy.exc import SQLAlchemyError
from sqlalchemy.orm import Session, sessionmaker

from .database import database_engine
from .federated import add_login_routes
from .households import add_household_routes
from .models import AccessSession, Profile, ProfileSnapshot
from .sessions import find_session


class AccountView(BaseModel):
    id: UUID


class ProfileName(BaseModel):
    model_config = ConfigDict(extra="forbid")
    name: Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=100)]


class ProfileView(BaseModel):
    model_config = ConfigDict(from_attributes=True)
    id: UUID
    name: str
    created_at: datetime


class SnapshotView(BaseModel):
    revision: int
    snapshot: str | None


class SnapshotWrite(BaseModel):
    model_config = ConfigDict(extra="forbid")
    revision: int = Field(ge=0, lt=2**63 - 1, strict=True)
    snapshot: str = Field(max_length=5_000_000)

    @field_validator("snapshot")
    @classmethod
    def check_sections(cls, value: str) -> str:
        try:
            value.encode("utf-8")
            data = json.loads(value)
        except (ValueError, RecursionError):
            raise ValueError("Invalid medication data") from None
        sections = {"inventory": list, "schedules": list, "inventoryHistory": list, "medicationHistory": dict}
        if (not isinstance(data, dict) or set(data) != sections.keys() | {"version"}
                or type(data.get("version")) is not int or data["version"] != 2
                or any(not isinstance(data[key], kind) for key, kind in sections.items())):
            raise ValueError("Invalid medication data")
        return value


def create_app(database_url: str | None = None) -> FastAPI:
    engine = database_engine(database_url)
    sessions = sessionmaker(engine, expire_on_commit=False)
    bearer = HTTPBearer(auto_error=False)

    @asynccontextmanager
    async def lifespan(_: FastAPI):
        try:
            yield
        finally:
            engine.dispose()

    app = FastAPI(title="MedicationTracker API", version="0.1.0", lifespan=lifespan)

    def database() -> Iterator[Session]:
        with sessions() as session:
            yield session

    @app.exception_handler(RequestValidationError)
    async def invalid_request(request: Request, error: RequestValidationError):
        if request.url.path.startswith("/v1/auth/"):
            return JSONResponse({"detail": "Invalid login request"}, status_code=422)
        if request.url.path.startswith("/v1/household-invitations/"):
            return JSONResponse({"detail": "Invalid invitation request"}, status_code=422,
                                headers={"Cache-Control": "no-store"})
        if request.url.path.startswith("/v1/households/") and (
            "/stock/" in request.url.path or request.url.path.endswith("/stock-intakes")
        ):
            return JSONResponse({"detail": "Invalid stock request"}, status_code=422,
                                headers={"Cache-Control": "no-store"})
        if request.url.path.startswith("/v1/households/") and request.url.path.endswith(("/state", "/state/intakes")):
            return JSONResponse({"detail": "Invalid person data"}, status_code=422,
                                headers={"Cache-Control": "no-store"})
        if request.url.path.endswith("/snapshot"):
            return JSONResponse({"detail": "Invalid snapshot request"}, status_code=422,
                                headers={"Cache-Control": "no-store"})
        return await request_validation_exception_handler(request, error)

    add_login_routes(app, database)

    def authenticated(
        db: Session = Depends(database),
        credentials: HTTPAuthorizationCredentials | None = Depends(bearer),
    ) -> AccessSession:
        session = find_session(db, credentials.credentials) if credentials else None
        if session is None:
            raise HTTPException(401, "Authentication required", headers={"WWW-Authenticate": "Bearer"})
        return session

    def owned_profile(db: Session, profile_id: UUID, session: AccessSession) -> Profile:
        profile = db.scalar(select(Profile).where(Profile.id == profile_id, Profile.user_id == session.user_id))
        if profile is None:
            raise HTTPException(404, "Profile not found")
        return profile

    @app.get("/health/live")
    def live():
        return {"status": "ok"}

    @app.get("/health/ready")
    def ready(db: Session = Depends(database)):
        try:
            db.execute(text("SELECT 1 FROM profile_snapshots LIMIT 1"))
        except SQLAlchemyError:
            raise HTTPException(503, "Database unavailable") from None
        return {"status": "ok"}

    @app.get("/v1/me", response_model=AccountView)
    def me(session: AccessSession = Depends(authenticated)):
        return AccountView(id=session.user_id)

    @app.delete("/v1/session", status_code=204)
    def logout(db: Session = Depends(database), session: AccessSession = Depends(authenticated)):
        session.revoked_at = datetime.now(timezone.utc)
        db.commit()
        return Response(status_code=204)

    @app.post("/v1/profiles", response_model=ProfileView, status_code=201)
    def create_profile(payload: ProfileName, db: Session = Depends(database),
                       session: AccessSession = Depends(authenticated)):
        profile = Profile(user_id=session.user_id, name=payload.name)
        db.add(profile)
        db.commit()
        return profile

    @app.get("/v1/profiles", response_model=list[ProfileView])
    def list_profiles(db: Session = Depends(database), session: AccessSession = Depends(authenticated)):
        return db.scalars(select(Profile).where(Profile.user_id == session.user_id)
                          .order_by(Profile.created_at, Profile.id)).all()

    @app.get("/v1/profiles/{profile_id}", response_model=ProfileView)
    def get_profile(profile_id: UUID, db: Session = Depends(database),
                    session: AccessSession = Depends(authenticated)):
        return owned_profile(db, profile_id, session)

    @app.patch("/v1/profiles/{profile_id}", response_model=ProfileView)
    def rename_profile(profile_id: UUID, payload: ProfileName, db: Session = Depends(database),
                       session: AccessSession = Depends(authenticated)):
        profile = owned_profile(db, profile_id, session)
        profile.name = payload.name
        db.commit()
        return profile

    @app.get("/v1/profiles/{profile_id}/snapshot", response_model=SnapshotView)
    def get_snapshot(profile_id: UUID, response: Response, db: Session = Depends(database),
                     session: AccessSession = Depends(authenticated)):
        owned_profile(db, profile_id, session)
        response.headers["Cache-Control"] = "no-store"
        saved = db.get(ProfileSnapshot, profile_id)
        return SnapshotView(revision=saved.revision, snapshot=saved.snapshot) if saved else SnapshotView(
            revision=0, snapshot=None
        )

    @app.put("/v1/profiles/{profile_id}/snapshot", response_model=SnapshotView)
    def write_snapshot(profile_id: UUID, payload: SnapshotWrite, response: Response, db: Session = Depends(database),
                       session: AccessSession = Depends(authenticated)):
        profile = db.scalar(select(Profile).where(Profile.id == profile_id, Profile.user_id == session.user_id)
                            .with_for_update())
        if profile is None:
            raise HTTPException(404, "Profile not found")
        saved = db.get(ProfileSnapshot, profile_id)
        revision = saved.revision if saved else 0
        if revision != payload.revision:
            raise HTTPException(409, "Profile data changed")
        if saved is None:
            db.add(ProfileSnapshot(profile_id=profile_id, revision=1, snapshot=payload.snapshot))
        else:
            saved.revision += 1
            saved.snapshot = payload.snapshot
        db.commit()
        response.headers["Cache-Control"] = "no-store"
        return SnapshotView(revision=revision + 1, snapshot=payload.snapshot)

    add_household_routes(app, database, authenticated)
    return app
