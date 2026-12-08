import os
from base64 import urlsafe_b64encode
from collections.abc import Callable
from datetime import datetime, timedelta, timezone
from functools import partial
from hashlib import sha256
from secrets import token_urlsafe
from typing import Literal
from urllib.parse import urlencode

import httpx
from fastapi import Depends, FastAPI, HTTPException
from fastapi.responses import JSONResponse
from google.auth.exceptions import GoogleAuthError, TransportError
from google.auth.transport.requests import Request as GoogleRequest
from google.oauth2 import id_token
from pydantic import BaseModel, ConfigDict, Field
from sqlalchemy import delete, func, select
from sqlalchemy.dialects.postgresql import insert
from sqlalchemy.orm import Session

from .models import Identity, LoginChallenge, User
from .sessions import issue_session, token_digest

Provider = Literal["google", "yandex"]
LOGIN_TTL = timedelta(minutes=5)
SESSION_TTL = timedelta(hours=24)


class LoginResponse(BaseModel):
    state: str
    proof: str
    authorization_url: str | None = None
    client_id: str | None = None


class Exchange(BaseModel):
    model_config = ConfigDict(extra="forbid")
    state: str = Field(min_length=43, max_length=43, pattern=r"^[A-Za-z0-9_-]+$")
    proof: str = Field(min_length=43, max_length=43, pattern=r"^[A-Za-z0-9_-]+$")
    credential: str = Field(min_length=1, max_length=8192)


def provider_config(provider: Provider) -> tuple[str, str | None]:
    client = os.getenv("GOOGLE_OAUTH_CLIENT_ID" if provider == "google" else "YANDEX_OAUTH_CLIENT_ID")
    redirect = os.getenv("YANDEX_OAUTH_REDIRECT_URI") if provider == "yandex" else None
    if not client or (provider == "yandex" and not redirect):
        raise HTTPException(503, "Login provider unavailable")
    return client, redirect


def get_subject(provider: Provider, payload: Exchange, client: str) -> str:
    try:
        if provider == "google":
            claims = id_token.verify_oauth2_token(payload.credential, partial(GoogleRequest(), timeout=8), client)
            android_ids = os.getenv("GOOGLE_OAUTH_ANDROID_CLIENT_IDS", "").split(",")
            allowed_parties = {client, *(value.strip() for value in android_ids if value.strip())}
            if claims.get("nonce") != payload.state or claims.get("azp", client) not in allowed_parties:
                raise ValueError("Unexpected Google claims")
            subject = claims.get("sub")
        else:
            fields = {
                "grant_type": "authorization_code",
                "code": payload.credential,
                "code_verifier": payload.proof,
                "client_id": client,
            }
            client_secret = os.getenv("YANDEX_OAUTH_CLIENT_SECRET")
            if client_secret:
                fields["client_secret"] = client_secret
            with httpx.Client(timeout=8) as http:
                response = http.post("https://oauth.yandex.ru/token", data=fields)
                if response.status_code == 429 or response.status_code >= 500:
                    raise HTTPException(502, "Login provider unavailable")
                response.raise_for_status()
                token = response.json()["access_token"]
                if not isinstance(token, str) or not token:
                    raise ValueError("Invalid Yandex token")
                response = http.get("https://login.yandex.ru/info", params={"format": "json"},
                                    headers={"Authorization": f"OAuth {token}"})
                if response.status_code == 429 or response.status_code >= 500:
                    raise HTTPException(502, "Login provider unavailable")
                response.raise_for_status()
                profile = response.json()
                if not isinstance(profile, dict) or profile.get("client_id") != client:
                    raise ValueError("Unexpected Yandex client")
                subject = profile.get("id")
        if not isinstance(subject, str) or not subject or len(subject) > 255:
            raise ValueError("Invalid subject")
        return subject
    except (TransportError, httpx.RequestError):
        raise HTTPException(502, "Login provider unavailable") from None
    except (GoogleAuthError, httpx.HTTPStatusError, ValueError, KeyError, TypeError):
        raise HTTPException(401, "Provider credential rejected") from None


def user_for_identity(db: Session, provider: Provider, subject: str) -> User:
    identity = db.get(Identity, (provider, subject))
    if identity is not None:
        return db.get_one(User, identity.user_id)

    candidate = User()
    db.add(candidate)
    db.flush()
    inserted = db.scalar(insert(Identity).values(provider=provider, subject=subject, user_id=candidate.id)
                         .on_conflict_do_nothing(index_elements=[Identity.provider, Identity.subject])
                         .returning(Identity.user_id))
    if inserted is not None:
        return candidate
    db.delete(candidate)
    user_id = db.scalar(select(Identity.user_id).where(Identity.provider == provider, Identity.subject == subject))
    if user_id is None:
        raise HTTPException(409, "Login changed, retry")
    return db.get_one(User, user_id)


def add_login_routes(app: FastAPI, database: Callable) -> None:
    @app.post("/v1/auth/{provider}/start", response_model=LoginResponse)
    def start(provider: Provider, flow: Literal["default", "main"] = "default", db: Session = Depends(database)):
        client, redirect = provider_config(provider)
        if provider == "yandex" and flow == "main":
            redirect = os.getenv("YANDEX_OAUTH_MAIN_REDIRECT_URI")
            if not redirect:
                raise HTTPException(503, "Login provider unavailable")
        state, proof = token_urlsafe(32), token_urlsafe(32)
        db.execute(delete(LoginChallenge).where(LoginChallenge.expires_at <= func.now()))
        db.add(LoginChallenge(state_digest=token_digest(state), provider=provider,
                              proof_digest=token_digest(proof), expires_at=datetime.now(timezone.utc) + LOGIN_TTL))
        db.commit()
        authorization_url = None
        if provider == "yandex":
            challenge = urlsafe_b64encode(sha256(proof.encode("ascii")).digest()).rstrip(b"=").decode("ascii")
            authorization_url = "https://oauth.yandex.ru/authorize?" + urlencode({
                "response_type": "code", "client_id": client, "redirect_uri": redirect, "state": state,
                "code_challenge": challenge, "code_challenge_method": "S256", "scope": "login:info",
            })
        return JSONResponse(LoginResponse(state=state, proof=proof, authorization_url=authorization_url,
                                          client_id=client if provider == "google" else None).model_dump(),
                            headers={"Cache-Control": "no-store"})

    @app.post("/v1/auth/{provider}/exchange")
    def exchange(provider: Provider, payload: Exchange, db: Session = Depends(database)):
        client, _ = provider_config(provider)
        state = db.scalar(delete(LoginChallenge).where(
            LoginChallenge.state_digest == token_digest(payload.state),
            LoginChallenge.proof_digest == token_digest(payload.proof),
            LoginChallenge.expires_at > func.now(), LoginChallenge.provider == provider,
        ).returning(LoginChallenge.state_digest))
        db.commit()
        if state is None:
            raise HTTPException(401, "Invalid or expired login challenge")
        subject = get_subject(provider, payload, client)
        user = user_for_identity(db, provider, subject)
        token = issue_session(db, user, lifetime=SESSION_TTL)
        db.commit()
        return JSONResponse({"access_token": token, "token_type": "Bearer", "expires_in": int(SESSION_TTL.total_seconds())},
                            headers={"Cache-Control": "no-store"})
