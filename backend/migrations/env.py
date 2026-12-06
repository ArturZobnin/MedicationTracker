from alembic import context

from tracker_api.database import database_engine
from tracker_api.models import Base


def migrate() -> None:
    connection = context.config.attributes.get("connection")
    if connection is not None:
        context.configure(connection=connection, target_metadata=Base.metadata)
        with context.begin_transaction():
            context.run_migrations()
        return
    engine = database_engine()
    try:
        if context.is_offline_mode():
            context.configure(url=engine.url.render_as_string(hide_password=False),
                              target_metadata=Base.metadata, literal_binds=True)
            with context.begin_transaction():
                context.run_migrations()
        else:
            with engine.connect() as connection:
                context.configure(connection=connection, target_metadata=Base.metadata)
                with context.begin_transaction():
                    context.run_migrations()
    finally:
        engine.dispose()


migrate()
