#!/bin/sh
set -eu
task_server_dir=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
task_venv=${AUTOMINUTES_VENV:-"$task_server_dir/.venv"}
if [ ! -x "$task_venv/bin/python" ]; then
  printf '%s\n' 'Run server/setup_mac.sh first (or set AUTOMINUTES_VENV to the installed environment).' >&2
  exit 1
fi
exec "$task_venv/bin/python" -m autominutes "$@"
