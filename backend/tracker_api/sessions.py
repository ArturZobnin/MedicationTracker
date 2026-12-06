from datetime import datetime, timedelta, timezone
from hashlib import sha256
from secrets import token_urlsafe

from sqlalchemy import func, select
from sqlalchemy.orm import Session

from .models import AccessSession, User


def token_digest(token: str) -> str:
    return sha256(token.encode("utf-8")).hexdigest()


def issue_session(db: Session, user: User, *, lifetime: timedelta) -> str:
    db.flush()
    token = token_urlsafe(32)
    db.add(AccessSession(token_digest=token_digest(token), user_id=user.id,
                         expires_at=datetime.now(timezone.utc) + lifetime))
    return token


def find_session(db: Session, token: str) -> AccessSession | None:
    return db.scalar(select(AccessSession).where(
        AccessSession.token_digest == token_digest(token),
        AccessSession.revoked_at.is_(None),
        AccessSession.expires_at > func.now(),
    ))
