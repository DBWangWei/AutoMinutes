#!/bin/sh
set -eu
task_server_dir=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
task_venv=${AUTOMINUTES_VENV:-"$task_server_dir/.venv"}
task_extra=""
case "${1:-}" in
  "") ;;
  --diarization) task_extra="[diarization]" ;;
  --help) printf '%s\n' 'Usage: server/setup_mac.sh [--diarization]' 'Installs Python service dependencies; does not download speech/LLM models or install system tools.'; exit 0 ;;
  *) printf '%s\n' 'Unknown argument. Use --help.' >&2; exit 2 ;;
esac
if command -v uv >/dev/null 2>&1; then
  if [ ! -x "$task_venv/bin/python" ]; then uv venv --python 3.11 "$task_venv"; fi
  if [ -n "$task_extra" ]; then
    UV_PROJECT_ENVIRONMENT="$task_venv" uv sync --project "$task_server_dir" --locked --no-dev --extra diarization
  else
    UV_PROJECT_ENVIRONMENT="$task_venv" uv sync --project "$task_server_dir" --locked --no-dev
  fi
else
  if [ ! -x "$task_venv/bin/python" ]; then python3 -m venv "$task_venv"; fi
  "$task_venv/bin/python" -m pip install -e "$task_server_dir$task_extra"
fi
printf '%s\n' 'Service dependencies installed.' 'Configure FFmpeg, whisper.cpp, a multilingual Whisper model, and Ollama as described in server/README.md.' 'Start with server/run_mac.sh. Model weights have not been downloaded by this script.'
