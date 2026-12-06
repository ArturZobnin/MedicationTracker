import os

from sqlalchemy import create_engine
from sqlalchemy.engine import make_url


def database_engine(url: str | None = None):
    database_url = make_url(url or os.environ["DATABASE_URL"])
    if database_url.drivername in {"postgres", "postgresql"}:
        database_url = database_url.set(drivername="postgresql+psycopg")
    return create_engine(database_url, pool_pre_ping=True)
