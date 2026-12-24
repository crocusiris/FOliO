import asyncio
from pathlib import Path
from typing import List, Union

import numpy as np
import uvicorn
from fastapi import FastAPI, File, HTTPException, UploadFile
from pydantic import BaseModel

BASE_DIR = Path(__file__).resolve().parent
SAMPLE_RATE = 16000
SEGMENT_SECONDS = 15
SEGMENT_BYTES = SAMPLE_RATE * SEGMENT_SECONDS * 4

app = FastAPI()
limiter = asyncio.Semaphore(1)
recognizer = None
tokenizer = None
embedding_session = None
success_counts = {"transcriptions": 0, "embeddings": 0}


class EmbeddingRequest(BaseModel):
    input: Union[str, List[str]]
    model: str = "bge"


class AudioDecodeError(Exception):
    pass


def load_recognizer():
    global recognizer
    if recognizer is None:
        import sherpa_onnx

        recognizer = sherpa_onnx.OfflineRecognizer.from_sense_voice(
            model=str(BASE_DIR / "sensevoice/model.int8.onnx"),
            tokens=str(BASE_DIR / "sensevoice/tokens.txt"),
            num_threads=4,
            use_itn=True,
            language="zh",
        )
    return recognizer


def load_embedding_models():
    global tokenizer, embedding_session
    if tokenizer is None or embedding_session is None:
        import onnxruntime as ort
        from tokenizers import Tokenizer

        local_tokenizer = Tokenizer.from_file(str(BASE_DIR / "bge/tokenizer.json"))
        local_tokenizer.enable_truncation(max_length=512)
        local_tokenizer.enable_padding()
        options = ort.SessionOptions()
        options.intra_op_num_threads = 2
        options.inter_op_num_threads = 1
        session = ort.InferenceSession(
            str(BASE_DIR / "bge/model_quantized.onnx"),
            sess_options=options,
            providers=["CPUExecutionProvider"],
        )
        tokenizer = local_tokenizer
        embedding_session = session
    return tokenizer, embedding_session


def recognize_segment(engine, samples):
    stream = engine.create_stream()
    stream.accept_waveform(SAMPLE_RATE, samples)
    engine.decode_stream(stream)
    return stream.result.text.strip()


async def transcribe_upload(upload, engine):
    try:
        process = await asyncio.create_subprocess_exec(
            "ffmpeg", "-hide_banner", "-loglevel", "error", "-protocol_whitelist", "pipe",
            "-i", "pipe:0", "-map", "0:a:0", "-vn", "-sn", "-dn",
            "-f", "f32le", "-acodec", "pcm_f32le",
            "-ar", str(SAMPLE_RATE), "-ac", "1", "pipe:1",
            stdin=asyncio.subprocess.PIPE,
            stdout=asyncio.subprocess.PIPE,
            stderr=asyncio.subprocess.PIPE,
        )
    except FileNotFoundError as exc:
        raise AudioDecodeError("ffmpeg unavailable") from exc

    async def feed_audio():
        try:
            while True:
                chunk = await upload.read(1024 * 1024)
                if not chunk:
                    break
                process.stdin.write(chunk)
                await process.stdin.drain()
        except (BrokenPipeError, ConnectionResetError):
            pass
        finally:
            process.stdin.close()

    feeder = asyncio.create_task(feed_audio())
    stderr_reader = asyncio.create_task(process.stderr.read())
    segments = []
    texts = []
    sample_offset = 0
    try:
        while True:
            try:
                pcm = await process.stdout.readexactly(SEGMENT_BYTES)
            except asyncio.IncompleteReadError as exc:
                pcm = exc.partial
            if pcm:
                samples = np.frombuffer(pcm, dtype="<f4").astype(np.float32, copy=True)
                text = await asyncio.to_thread(recognize_segment, engine, samples)
                start = sample_offset / SAMPLE_RATE
                end = (sample_offset + len(samples)) / SAMPLE_RATE
                segments.append({
                    "id": len(segments), "start": start, "end": end, "text": text,
                })
                texts.append(text)
                sample_offset += len(samples)
            if len(pcm) < SEGMENT_BYTES:
                break

        return_code = await process.wait()
        await feeder
        await stderr_reader
        if return_code != 0:
            raise AudioDecodeError("audio decode failed")
    finally:
        if process.returncode is None:
            process.kill()
        await process.wait()
        await asyncio.gather(feeder, stderr_reader, return_exceptions=True)

    return {
        "task": "transcribe",
        "language": "zh",
        "duration": sample_offset / SAMPLE_RATE,
        "text": "".join(texts),
        "segments": segments,
    }


@app.post("/v1/audio/transcriptions")
async def transcriptions(file: UploadFile = File(...)):
    async with limiter:
        try:
            engine = await asyncio.to_thread(load_recognizer)
        except Exception as exc:
            raise HTTPException(503, "ASR 模型加载失败") from exc
        try:
            result = await transcribe_upload(file, engine)
        except AudioDecodeError as exc:
            raise HTTPException(400, "音频解码失败") from exc
        except Exception as exc:
            raise HTTPException(500, "转写失败") from exc
        finally:
            await file.close()
    success_counts["transcriptions"] += 1
    return result


@app.post("/v1/embeddings")
async def embeddings(request: EmbeddingRequest):
    inputs = [request.input] if isinstance(request.input, str) else request.input
    if not inputs or not all(isinstance(item, str) for item in inputs):
        raise HTTPException(400, "input 必须是非空字符串或字符串数组")

    async with limiter:
        try:
            local_tokenizer, session = await asyncio.to_thread(load_embedding_models)
            encodings = await asyncio.to_thread(local_tokenizer.encode_batch, inputs)
            values = {
                "input_ids": [item.ids for item in encodings],
                "attention_mask": [item.attention_mask for item in encodings],
                "token_type_ids": [item.type_ids for item in encodings],
            }
            feeds = {}
            for model_input in session.get_inputs():
                if model_input.name not in values:
                    raise RuntimeError("unsupported model input")
                dtype = np.int64 if model_input.type == "tensor(int64)" else np.int32
                feeds[model_input.name] = np.asarray(values[model_input.name], dtype=dtype)
            output = await asyncio.to_thread(session.run, None, feeds)
            hidden = output[0]
            if hidden.ndim != 3 or hidden.shape[2] != 512:
                raise RuntimeError("unexpected embedding shape")
            vectors = hidden[:, 0, :].astype(np.float32)
            norms = np.linalg.norm(vectors, axis=1, keepdims=True)
            if not np.all(np.isfinite(vectors)) or np.any(norms == 0):
                raise RuntimeError("invalid embedding")
            vectors = vectors / norms
        except HTTPException:
            raise
        except Exception as exc:
            raise HTTPException(500, "Embedding 推理失败") from exc

    success_counts["embeddings"] += 1
    token_count = sum(sum(item.attention_mask) for item in encodings)
    return {
        "object": "list",
        "data": [
            {"object": "embedding", "index": index, "embedding": vector.tolist()}
            for index, vector in enumerate(vectors)
        ],
        "model": "bge-small-zh-v1.5",
        "usage": {"prompt_tokens": token_count, "total_tokens": token_count},
    }


@app.get("/health")
async def health():
    return {
        "status": "ok",
        "models": {
            "sensevoice": recognizer is not None,
            "bge": embedding_session is not None,
        },
        "successful_requests": success_counts,
    }


if __name__ == "__main__":
    uvicorn.run(
        app, host="127.0.0.1", port=17868,
        workers=1, limit_concurrency=4, access_log=False,
    )
