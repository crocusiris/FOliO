#!/usr/bin/env bash
# Direct public downloads. Use four bounded HTTP ranges when aria2c is installed.
set -euo pipefail
tools="$HOME/.local/share/folio/aria2"
clean=(env -i HOME="$HOME" PATH="$PATH" LANG=C.UTF-8)
if [[ -x "$tools/bin/aria2c" ]]; then
    clean+=(PATH="$tools/bin:$PATH" LD_LIBRARY_PATH="$tools/lib/x86_64-linux-gnu")
fi
opts=(--proxy "" --http-chunk-size 4194304)
if "${clean[@]}" aria2c -v >/dev/null 2>&1; then
    opts+=(--downloader "aria2c" --downloader-args "aria2c:-x4 -s4 -j4 -k4M --max-tries=3 --retry-wait=1")
fi
exec "${clean[@]}" yt-dlp "${opts[@]}" "$@"
