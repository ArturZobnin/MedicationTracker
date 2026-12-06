import os
import subprocess
import sys


def main() -> None:
    subprocess.run([sys.executable, "-m", "alembic", "upgrade", "head"], check=True)
    os.execv(sys.executable, [
        sys.executable, "-m", "uvicorn", "tracker_api.main:create_app", "--factory",
        "--host", "0.0.0.0", "--port", os.environ.get("PORT", "10000"),
    ])


if __name__ == "__main__":
    main()
