from collections.abc import Callable
from datetime import date, datetime, timezone
from hashlib import sha256
from uuid import UUID, uuid4

from fastapi import Depends, FastAPI, HTTPException, Response
from pydantic import BaseModel, ConfigDict, Field, ValidationError, model_validator
from sqlalchemy import select
from sqlalchemy.orm import Session

from .models import AccessSession, Household, HouseholdPerson, HouseholdPersonState
from .household_stock import StockIntake, deduct_stock


class DoseTimeData(BaseModel):
    model_config = ConfigDict(extra="allow")
    time: str


class ScheduleData(BaseModel):
    model_config = ConfigDict(extra="allow")
    id: str
    medicationId: str
    dosage: str
    startDate: str
    times: list[DoseTimeData]


class MedicationSnapshotData(BaseModel):
    model_config = ConfigDict(extra="allow")
    name: str


class HistoryData(BaseModel):
    model_config = ConfigDict(extra="allow")
    id: str
    scheduledDate: str
    scheduledTime: str
    medicationSnapshot: MedicationSnapshotData
    status: str


class PersonData(BaseModel):
    model_config = ConfigDict(extra="forbid")
    schedules: list[ScheduleData]
    history: list[HistoryData]
    medication_names: dict[str, str] = Field(default_factory=dict)

    @model_validator(mode="after")
    def unique_records(self):
        if len({record.id for record in self.schedules}) != len(self.schedules):
            raise ValueError("Duplicate schedule ID")
        if len({record.id for record in self.history}) != len(self.history):
            raise ValueError("Duplicate history ID")
        return self


class PersonStateWrite(BaseModel):
    model_config = ConfigDict(extra="forbid")
    revision: int = Field(strict=True, ge=0, lt=2**63 - 1)
    data: PersonData


class ConfirmDose(BaseModel):
    model_config = ConfigDict(extra="forbid")
    schedule_id: str = Field(min_length=1, max_length=255)
    time_id: str = Field(min_length=1, max_length=255)
    day: date


def add_person_state_routes(app: FastAPI, database: Callable, authenticated: Callable) -> None:
    path = "/v1/households/{home_id}/people/{person_id}/state"

    def authorize(db: Session, home_id: UUID, person_id: UUID, user_id: UUID,
                  *, initial_upload: bool = False, write: bool = False, mark: bool = False) -> None:
        # Use the same household lock as claiming invitations and changing delegation.
        home = db.scalar(select(Household).where(Household.id == home_id).with_for_update())
        person = db.get(HouseholdPerson, person_id) if home is not None else None
        if person is None or person.household_id != home_id:
            raise HTTPException(404, "Person not found")
        if person.user_id == user_id:
            return
        if home.owner_id != user_id:
            raise HTTPException(404, "Person not found")
        if person.user_id is None or (person.owner_can_read and (
            (not write and not mark) or ((initial_upload or mark) and person.owner_can_mark)
        )):
            return
        raise HTTPException(403, "Person data access denied")

    @app.get(path)
    def read(home_id: UUID, person_id: UUID, response: Response, db: Session = Depends(database),
             session: AccessSession = Depends(authenticated)):
        authorize(db, home_id, person_id, session.user_id)
        response.headers["Cache-Control"] = "no-store"
        state = db.get(HouseholdPersonState, person_id)
        if state is None:
            return {"revision": 0, "data": None}
        return {"revision": state.revision, "data": PersonData.model_validate_json(state.data)}

    @app.put(path)
    def write(home_id: UUID, person_id: UUID, payload: PersonStateWrite, response: Response,
              db: Session = Depends(database), session: AccessSession = Depends(authenticated)):
        authorize(db, home_id, person_id, session.user_id, write=True, initial_upload=payload.revision == 0)
        body = payload.data.model_dump_json()
        if len(body.encode("utf-8")) > 5_000_000:
            raise HTTPException(413, "Person data is too large")
        state = db.get(HouseholdPersonState, person_id)
        revision = state.revision if state is not None else 0
        if payload.revision != revision:
            raise HTTPException(409, "Person data revision conflict")
        next_revision = revision + 1
        if state is None:
            db.add(HouseholdPersonState(person_id=person_id, revision=next_revision, data=body))
        else:
            state.revision = next_revision
            state.data = body
        db.commit()
        response.headers["Cache-Control"] = "no-store"
        return {"revision": next_revision}

    @app.post(path + "/intakes")
    def confirm(home_id: UUID, person_id: UUID, payload: ConfirmDose, response: Response,
                db: Session = Depends(database), session: AccessSession = Depends(authenticated)):
        authorize(db, home_id, person_id, session.user_id, mark=True)
        response.headers["Cache-Control"] = "no-store"
        state = db.get(HouseholdPersonState, person_id)
        if state is None:
            raise HTTPException(404, "Person data not found")
        data = PersonData.model_validate_json(state.data)
        day = payload.day.isoformat()
        event_id = f"{payload.schedule_id}:{payload.time_id}:{day}"
        matching = [record for record in data.history if getattr(record, "eventId", None) == event_id]
        if matching:
            if matching[-1].status == "taken":
                return {"revision": state.revision}
            raise HTTPException(409, "Dose already resolved")
        schedule = next((row for row in data.schedules if row.id == payload.schedule_id), None)
        if schedule is None:
            raise HTTPException(404, "Schedule not found")
        end = getattr(schedule, "endDate", None)
        days = getattr(schedule, "days", None)
        slot = next((row for row in schedule.times if getattr(row, "id", None) == payload.time_id), None)
        if (getattr(schedule, "active", None) is not True or getattr(schedule, "deletedAt", None) is not None
                or day < schedule.startDate or (isinstance(end, str) and day > end)
                or not isinstance(days, list) or payload.day.isoweekday() not in days or slot is None):
            raise HTTPException(409, "Dose is not scheduled")
        try:
            deduction = StockIntake(
                person_id=person_id, event_id=sha256(event_id.encode()).hexdigest(),
                medication_id=sha256(schedule.medicationId.encode()).hexdigest(),
                quantity=getattr(schedule, "quantityPerIntake", None),
            )
        except ValidationError:
            raise HTTPException(422, "Invalid scheduled quantity") from None
        item = deduct_stock(db, home_id, deduction)
        data.history.append(HistoryData(
            id=str(uuid4()), eventId=event_id, scheduleId=schedule.id, timeId=payload.time_id,
            medicationId=schedule.medicationId, scheduledDate=day, scheduledTime=slot.time,
            takenAt=datetime.now(timezone.utc).isoformat(), status="taken",
            medicationSnapshot=MedicationSnapshotData(
                name=item.name, form="", dosage=schedule.dosage, quantity=float(deduction.quantity),
                unit=item.unit, trackingMode=item.tracking_mode,
            ),
        ))
        state.data = data.model_dump_json()
        state.revision += 1
        revision = state.revision
        db.commit()
        return {"revision": revision}
