"""Add shared stock and a receipt for each confirmed intake."""

import sqlalchemy as sa
from alembic import op

revision = "0005_household_stock"
down_revision = "0004_households"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.create_table(
        "household_stock",
        sa.Column("household_id", sa.Uuid(), sa.ForeignKey("households.id", ondelete="CASCADE"), primary_key=True),
        sa.Column("medication_id", sa.String(100), primary_key=True),
        sa.Column("name", sa.String(160), nullable=False),
        sa.Column("unit", sa.String(60), nullable=False),
        sa.Column("tracking_mode", sa.String(7), nullable=False),
        sa.Column("quantity", sa.Numeric(24, 12), nullable=False),
    )
    op.create_table(
        "household_stock_intakes",
        sa.Column("household_id", sa.Uuid(), primary_key=True),
        sa.Column("person_id", sa.Uuid(), sa.ForeignKey("household_people.id", ondelete="CASCADE"), primary_key=True),
        sa.Column("event_id", sa.String(255), primary_key=True),
        sa.Column("medication_id", sa.String(100), nullable=False),
        sa.Column("quantity", sa.Numeric(24, 12), nullable=False),
        sa.ForeignKeyConstraint(
            ["household_id", "medication_id"], ["household_stock.household_id", "household_stock.medication_id"],
            name="fk_household_stock_intake_medication", ondelete="CASCADE",
        ),
    )


def downgrade() -> None:
    op.drop_table("household_stock_intakes")
    op.drop_table("household_stock")
