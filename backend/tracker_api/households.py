from collections.abc import Callable
from datetime import datetime, timedelta, timezone
from secrets import token_urlsafe
from typing import Annotated
from uuid import UUID

from fastapi import Depends, FastAPI, HTTPException, Response
from pydantic import BaseModel, ConfigDict, Field, StringConstraints
from sqlalchemy import select
from sqlalchemy.orm import Session

from .household_person_state import add_person_state_routes
from .household_stock import add_stock_routes
from .models import AccessSession, Household, HouseholdInvite, HouseholdPerson, User
from .sessions import token_digest


Name = Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=60)]


class PersonName(BaseModel):
    model_config = ConfigDict(extra="forbid")
    name: Name
    source_id: Annotated[str, StringConstraints(pattern=r"^[A-Za-z0-9_-]{1,100}$")] | None = None


class CreateHousehold(BaseModel):
    model_config = ConfigDict(extra="forbid")
    name: Name
    owner_name: Name
    source_id: UUID | None = None


class InviteCode(BaseModel):
    model_config = ConfigDict(extra="forbid")
    code: str = Field(pattern=r"^[A-Za-z0-9_-]{43}$")


class Delegation(BaseModel):
    model_config = ConfigDict(extra="forbid")
    owner_can_read: bool = Field(strict=True)
    owner_can_mark: bool = Field(strict=True)


def add_household_routes(app: FastAPI, database: Callable, authenticated: Callable) -> None:
    def home_for_owner(db: Session, home_id: UUID, user_id: UUID) -> Household:
        home = db.scalar(select(Household).where(Household.id == home_id, Household.owner_id == user_id).with_for_update())
        if home is None:
            raise HTTPException(404, "Household not found")
        return home

    def member(db: Session, home_id: UUID, user_id: UUID) -> HouseholdPerson | None:
        return db.scalar(select(HouseholdPerson).where(
            HouseholdPerson.household_id == home_id, HouseholdPerson.user_id == user_id
        ))

    def person_view(person: HouseholdPerson, *, include_source: bool = False) -> dict:
        view = {"id": person.id, "name": person.name, "claimed": person.user_id is not None,
                "owner_can_read": person.owner_can_read, "owner_can_mark": person.owner_can_mark}
        if include_source and person.source_id is not None:
            view["source_id"] = person.source_id
        return view

    def home_view(home: Household, person: HouseholdPerson, user_id: UUID) -> dict:
        view = {"id": home.id, "name": home.name, "person_id": person.id, "is_owner": home.owner_id == user_id}
        if view["is_owner"] and home.source_id is not None:
            view["source_id"] = home.source_id
        return view

    def resolve_invite(db: Session, code: str, *, lock: bool = False) -> tuple[Household, HouseholdPerson, HouseholdInvite]:
        digest = token_digest(code)
        lookup = db.execute(select(HouseholdPerson.household_id, HouseholdPerson.id)
                            .join(HouseholdInvite).where(HouseholdInvite.digest == digest)).one_or_none()
        if lookup is None:
            raise HTTPException(404, "Invitation unavailable")
        home = db.get_one(Household, lookup.household_id, with_for_update=lock)
        invite = db.get(HouseholdInvite, lookup.id)
        person = db.get_one(HouseholdPerson, lookup.id)
        if (invite is None or invite.digest != digest or invite.expires_at <= datetime.now(timezone.utc)
                or person.user_id is not None):
            raise HTTPException(404, "Invitation unavailable")
        return home, person, invite

    @app.post("/v1/households", status_code=201)
    def create(payload: CreateHousehold, db: Session = Depends(database),
               session: AccessSession = Depends(authenticated)):
        if payload.source_id is not None:
            db.get_one(User, session.user_id, with_for_update=True)
            existing = db.scalar(select(Household).where(
                Household.owner_id == session.user_id, Household.source_id == payload.source_id
            ))
            if existing is not None:
                return home_view(existing, member(db, existing.id, session.user_id), session.user_id)
        home = Household(name=payload.name, owner_id=session.user_id, source_id=payload.source_id)
        db.add(home)
        db.flush()
        person = HouseholdPerson(household_id=home.id, name=payload.owner_name, user_id=session.user_id,
                                 source_id="self" if payload.source_id is not None else None,
                                 owner_can_read=True, owner_can_mark=True)
        db.add(person)
        db.commit()
        return home_view(home, person, session.user_id)

    @app.get("/v1/households")
    def list_homes(db: Session = Depends(database), session: AccessSession = Depends(authenticated)):
        return [home_view(home, person, session.user_id) for home, person in db.execute(
            select(Household, HouseholdPerson).join(HouseholdPerson)
            .where(HouseholdPerson.user_id == session.user_id).order_by(Household.name, Household.id)
        )]

    @app.get("/v1/households/{home_id}/people")
    def roster(home_id: UUID, db: Session = Depends(database), session: AccessSession = Depends(authenticated)):
        self_person = member(db, home_id, session.user_id)
        if self_person is None:
            raise HTTPException(404, "Household not found")
        home = db.get_one(Household, home_id)
        if home.owner_id != session.user_id:
            return [person_view(self_person)]
        return [person_view(person, include_source=True) for person in db.scalars(select(HouseholdPerson)
                .where(HouseholdPerson.household_id == home_id).order_by(HouseholdPerson.name, HouseholdPerson.id))]

    @app.post("/v1/households/{home_id}/people", status_code=201)
    def add_person(home_id: UUID, payload: PersonName, db: Session = Depends(database),
                   session: AccessSession = Depends(authenticated)):
        home_for_owner(db, home_id, session.user_id)
        people = list(db.scalars(select(HouseholdPerson).where(HouseholdPerson.household_id == home_id)))
        if payload.source_id is not None:
            existing = next((person for person in people if person.source_id == payload.source_id), None)
            if existing is not None:
                return person_view(existing, include_source=True)
        if any(person.name.casefold() == payload.name.casefold() for person in people):
            raise HTTPException(409, "This name is already in the household")
        person = HouseholdPerson(household_id=home_id, name=payload.name, source_id=payload.source_id)
        db.add(person)
        db.commit()
        return person_view(person, include_source=True)

    @app.post("/v1/households/{home_id}/people/{person_id}/invite", status_code=201)
    def invite_person(home_id: UUID, person_id: UUID, response: Response, db: Session = Depends(database),
                      session: AccessSession = Depends(authenticated)):
        home_for_owner(db, home_id, session.user_id)
        person = db.get(HouseholdPerson, person_id)
        if person is None or person.household_id != home_id:
            raise HTTPException(404, "Person not found")
        if person.user_id is not None:
            raise HTTPException(409, "Person already linked")
        code = token_urlsafe(32)
        expires = datetime.now(timezone.utc) + timedelta(hours=24)
        db.merge(HouseholdInvite(person_id=person.id, digest=token_digest(code), expires_at=expires))
        db.commit()
        response.headers["Cache-Control"] = "no-store"
        return {"code": code, "expires_at": expires}

    @app.post("/v1/household-invitations/preview")
    def preview(payload: InviteCode, response: Response, db: Session = Depends(database),
                session: AccessSession = Depends(authenticated)):
        home, person, invite = resolve_invite(db, payload.code)
        response.headers["Cache-Control"] = "no-store"
        return {"household_name": home.name, "person_name": person.name, "expires_at": invite.expires_at}

    @app.post("/v1/household-invitations/claim")
    def claim(payload: InviteCode, response: Response, db: Session = Depends(database),
              session: AccessSession = Depends(authenticated)):
        home, person, invite = resolve_invite(db, payload.code, lock=True)
        if member(db, home.id, session.user_id) is not None:
            raise HTTPException(409, "Account already linked to this household")
        person.user_id = session.user_id
        person.owner_can_read = False
        person.owner_can_mark = False
        db.delete(invite)
        db.commit()
        response.headers["Cache-Control"] = "no-store"
        return home_view(home, person, session.user_id)

    @app.put("/v1/households/{home_id}/delegation")
    def update_delegation(home_id: UUID, payload: Delegation, db: Session = Depends(database),
                          session: AccessSession = Depends(authenticated)):
        person = member(db, home_id, session.user_id)
        if person is None:
            raise HTTPException(404, "Household not found")
        if db.get_one(Household, home_id, with_for_update=True).owner_id == session.user_id:
            raise HTTPException(409, "Owner permissions cannot be changed")
        if payload.owner_can_mark and not payload.owner_can_read:
            raise HTTPException(422, "Marking requires permission to view")
        person.owner_can_read = payload.owner_can_read
        person.owner_can_mark = payload.owner_can_mark
        db.commit()
        return person_view(person)

    add_stock_routes(app, database, authenticated, member, home_for_owner)
    add_person_state_routes(app, database, authenticated)
