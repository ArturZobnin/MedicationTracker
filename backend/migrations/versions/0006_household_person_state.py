"""Store schedules and history on the persistent household person card."""

import sqlalchemy as sa
from alembic import op

revision = "0006_household_person_state"
down_revision = "0005_household_stock"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.create_table(
        "household_person_states",
        sa.Column("person_id", sa.Uuid(), sa.ForeignKey("household_people.id", ondelete="CASCADE"), primary_key=True),
        sa.Column("revision", sa.BigInteger(), nullable=False),
        sa.Column("data", sa.Text(), nullable=False),
    )


def downgrade() -> None:
    op.drop_table("household_person_states")
