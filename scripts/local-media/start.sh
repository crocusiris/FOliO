#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
CACHE_DIR="${XDG_CACHE_HOME:-$HOME/.cache}/folio/local-media"
VENV_DIR="$CACHE_DIR/venv"

for command_name in uv curl ffmpeg sha256sum; do
    if ! command -v "$command_name" >/dev/null 2>&1; then
        echo "缺少命令：$command_name" >&2
        exit 1
    fi
done

mkdir -p -- "$CACHE_DIR"
export RAYON_NUM_THREADS=2 OMP_NUM_THREADS=1 OPENBLAS_NUM_THREADS=1

if [[ ! -x "$VENV_DIR/bin/python" ]]; then
    uv venv --python 3.12 "$VENV_DIR"
fi
uv pip install --python "$VENV_DIR/bin/python" --requirement "$SCRIPT_DIR/requirements.txt"

expected_checksum() {
    local relative_path="$1"
    local checksum path
    while read -r checksum path; do
        if [[ "$path" == "$relative_path" ]]; then
            printf '%s\n' "$checksum"
            return 0
        fi
    done < "$SCRIPT_DIR/models.sha256"
    echo "models.sha256 中缺少 $relative_path" >&2
    return 1
}

checksum_matches() {
    local path="$1" expected="$2" actual
    [[ -f "$path" ]] || return 1
    actual="$(sha256sum "$path")"
    [[ "${actual%% *}" == "$expected" ]]
}

download_model() {
    local relative_path="$1" source_url="$2"
    local target="$CACHE_DIR/$relative_path"
    local partial="$target.part"
    local expected actual

    expected="$(expected_checksum "$relative_path")"
    if checksum_matches "$target" "$expected"; then
        echo "模型已存在且校验通过，跳过：$relative_path"
        return 0
    fi

    mkdir -p -- "$(dirname -- "$target")"
    echo "下载模型：$relative_path"
    if ! curl --disable --fail --location --retry 3 --continue-at - \
        --output "$partial" "$source_url"; then
        echo "下载未完成，可重新运行脚本续传：$relative_path" >&2
        return 1
    fi

    actual="$(sha256sum "$partial")"
    actual="${actual%% *}"
    if [[ "$actual" != "$expected" ]]; then
        mv -- "$partial" "$partial.invalid"
        echo "SHA256 校验失败：$relative_path" >&2
        return 1
    fi
    mv -- "$partial" "$target"
    echo "SHA256 校验通过：$relative_path"
}

download_model \
    "sensevoice/model.int8.onnx" \
    "https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/main/model.int8.onnx"
download_model \
    "sensevoice/tokens.txt" \
    "https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/main/tokens.txt"
download_model \
    "bge/model_quantized.onnx" \
    "https://huggingface.co/Xenova/bge-small-zh-v1.5/resolve/main/onnx/model_quantized.onnx"
download_model \
    "bge/tokenizer.json" \
    "https://huggingface.co/Xenova/bge-small-zh-v1.5/resolve/main/tokenizer.json"

cp -- "$SCRIPT_DIR/local_media.py" "$CACHE_DIR/local_media.py"
exec env -i HOME="$HOME" PATH="$PATH" LANG=C.UTF-8 RAYON_NUM_THREADS=2 OMP_NUM_THREADS=1 OPENBLAS_NUM_THREADS=1 "$VENV_DIR/bin/python" "$CACHE_DIR/local_media.py"
