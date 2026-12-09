"""Add households, person slots and expiring invitations."""

import sqlalchemy as sa
from alembic import op

revision = "0004_households"
down_revision = "0003_profile_snapshots"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.create_table(
        "households",
        sa.Column("id", sa.Uuid(), primary_key=True),
        sa.Column("name", sa.String(60), nullable=False),
        sa.Column("owner_id", sa.Uuid(), sa.ForeignKey("users.id", ondelete="CASCADE"), nullable=False),
        sa.Column("source_id", sa.Uuid(), nullable=True),
        sa.UniqueConstraint("owner_id", "source_id", name="uq_household_owner_source"),
    )
    op.create_index("ix_households_owner_id", "households", ["owner_id"])
    op.create_table(
        "household_people",
        sa.Column("id", sa.Uuid(), primary_key=True),
        sa.Column("household_id", sa.Uuid(), sa.ForeignKey("households.id", ondelete="CASCADE"), nullable=False),
        sa.Column("name", sa.String(60), nullable=False),
        sa.Column("source_id", sa.String(100), nullable=True),
        sa.Column("user_id", sa.Uuid(), sa.ForeignKey("users.id", ondelete="SET NULL"), nullable=True),
        sa.Column("owner_can_mark", sa.Boolean(), nullable=False, server_default=sa.false()),
        sa.Column("owner_can_read", sa.Boolean(), nullable=False, server_default=sa.false()),
        sa.UniqueConstraint("household_id", "user_id", name="uq_household_person_account"),
        sa.UniqueConstraint("household_id", "source_id", name="uq_household_person_source"),
    )
    op.create_index("ix_household_people_household_id", "household_people", ["household_id"])
    op.create_index("ix_household_people_user_id", "household_people", ["user_id"])
    op.create_table(
        "household_invites",
        sa.Column("person_id", sa.Uuid(), sa.ForeignKey("household_people.id", ondelete="CASCADE"), primary_key=True),
        sa.Column("digest", sa.String(64), nullable=False, unique=True),
        sa.Column("expires_at", sa.DateTime(timezone=True), nullable=False),
    )


def downgrade() -> None:
    op.drop_table("household_invites")
    op.drop_table("household_people")
    op.drop_table("households")
