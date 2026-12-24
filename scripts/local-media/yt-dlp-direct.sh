#!/usr/bin/env bash
# Optional direct route for public video downloads. Keep application secrets out of child processes.
set -euo pipefail
exec env -i HOME="$HOME" PATH="$PATH" LANG=C.UTF-8 yt-dlp --proxy "" --http-chunk-size 4194304 "$@"
