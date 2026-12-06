import argparse
import os
from datetime import timedelta

from sqlalchemy.orm import Session

from .database import database_engine
from .models import User
from .sessions import issue_session


def main() -> None:
    parser = argparse.ArgumentParser(description="Create a temporary account in the local development database.")
    parser.parse_args()
    if os.environ.get("TRACKER_ENV") != "development":
        parser.error("Set TRACKER_ENV=development on a local development instance.")
    engine = database_engine()
    try:
        with Session(engine) as db, db.begin():
            user = User()
            db.add(user)
            token = issue_session(db, user, lifetime=timedelta(hours=1))
        print(token)
    finally:
        engine.dispose()


if __name__ == "__main__":
    main()
