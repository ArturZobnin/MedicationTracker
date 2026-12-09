from collections.abc import Callable
from decimal import Decimal
from typing import Annotated, Literal
from uuid import UUID

from fastapi import Depends, FastAPI, HTTPException, Response
from pydantic import BaseModel, ConfigDict, Field, StringConstraints
from sqlalchemy import select
from sqlalchemy.orm import Session

from .models import AccessSession, Household, HouseholdPerson, HouseholdStock, HouseholdStockIntake


MedicationId = Annotated[str, StringConstraints(pattern=r"^[A-Za-z0-9_-]{1,100}$")]
Quantity = Annotated[Decimal, Field(ge=0, max_digits=24, decimal_places=12)]


class StockItem(BaseModel):
    model_config = ConfigDict(extra="forbid")
    name: Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=160)]
    unit: Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=60)]
    tracking_mode: Literal["precise", "unit", "usage"]
    quantity: Quantity


class StockIntake(BaseModel):
    model_config = ConfigDict(extra="forbid")
    person_id: UUID
    event_id: Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=255)]
    medication_id: MedicationId
    quantity: Annotated[Quantity, Field(gt=0)]


def stock_view(item: HouseholdStock) -> dict:
    return {"medication_id": item.medication_id, "name": item.name, "unit": item.unit,
            "tracking_mode": item.tracking_mode, "quantity": format(item.quantity, "f")}


def validate_quantity(quantity: Decimal, mode: str) -> None:
    if mode != "precise" and quantity != quantity.to_integral_value():
        raise HTTPException(422, "This tracking mode requires a whole quantity")


def deduct_stock(db: Session, home_id: UUID, payload: StockIntake) -> HouseholdStock:
    """Apply a deduction while the caller holds the household write lock."""
    receipt = db.get(HouseholdStockIntake, (home_id, payload.person_id, payload.event_id))
    if receipt is not None and (receipt.medication_id != payload.medication_id or receipt.quantity != payload.quantity):
        raise HTTPException(409, "Intake already recorded with different details")
    item = db.get(HouseholdStock, (home_id, payload.medication_id))
    if item is None:
        raise HTTPException(404, "Medication not found")
    if receipt is None:
        validate_quantity(payload.quantity, item.tracking_mode)
        if item.tracking_mode != "usage":
            if item.quantity < payload.quantity:
                raise HTTPException(409, "Insufficient stock")
            item.quantity -= payload.quantity
        db.add(HouseholdStockIntake(household_id=home_id, **payload.model_dump()))
    return item


def add_stock_routes(app: FastAPI, database: Callable, authenticated: Callable, member: Callable,
                     home_for_owner: Callable) -> None:
    @app.get("/v1/households/{home_id}/stock")
    def list_stock(home_id: UUID, response: Response, db: Session = Depends(database),
                   session: AccessSession = Depends(authenticated)):
        if member(db, home_id, session.user_id) is None:
            raise HTTPException(404, "Household not found")
        response.headers["Cache-Control"] = "no-store"
        items = db.scalars(select(HouseholdStock).where(HouseholdStock.household_id == home_id)
                           .order_by(HouseholdStock.name, HouseholdStock.medication_id))
        return [stock_view(item) for item in items]

    @app.put("/v1/households/{home_id}/stock/{medication_id}")
    def register_item(home_id: UUID, medication_id: MedicationId, payload: StockItem, response: Response,
                      db: Session = Depends(database), session: AccessSession = Depends(authenticated)):
        home_for_owner(db, home_id, session.user_id)
        validate_quantity(payload.quantity, payload.tracking_mode)
        item = db.get(HouseholdStock, (home_id, medication_id))
        if item is None:
            item = HouseholdStock(household_id=home_id, medication_id=medication_id, **payload.model_dump())
            db.add(item)
            db.commit()
        response.headers["Cache-Control"] = "no-store"
        return stock_view(item)

    @app.post("/v1/households/{home_id}/stock-intakes")
    def confirm_intake(home_id: UUID, payload: StockIntake, response: Response, db: Session = Depends(database),
                       session: AccessSession = Depends(authenticated)):
        if member(db, home_id, session.user_id) is None:
            raise HTTPException(404, "Household not found")
        home = db.get_one(Household, home_id, with_for_update=True)
        person = db.get(HouseholdPerson, payload.person_id)
        if person is None or person.household_id != home_id:
            raise HTTPException(404, "Person not found")
        can_mark = person.user_id == session.user_id or (
            home.owner_id == session.user_id and (person.user_id is None or person.owner_can_mark)
        )
        if not can_mark:
            raise HTTPException(403, "Cannot confirm intakes for this person")
        item = deduct_stock(db, home_id, payload)
        db.commit()
        response.headers["Cache-Control"] = "no-store"
        return stock_view(item)
