#!/usr/bin/env python3
"""评测本地 FOliO 的章节覆盖率，测量只读接口的延迟与错误率。"""
import argparse
import concurrent.futures
import datetime
import http.client
import json
import math
import os
from pathlib import Path
import re
import secrets
import sys
import time
import unicodedata
from urllib.parse import urlencode, urlsplit


CHUNK_BYTES = 5 * 1024 * 1024
GOAL = "概括整门课程的内容，按顺序列出所有章节"
STATUS = "/analysis/analysis-status"
TIMELINE = "/analysis/timeline"
MAX_RESPONSE = 8 * 1024 * 1024


class EvalError(Exception):
    """Only local messages and HTTP status codes, never tokens or response bodies."""


def local_address(url):
    try:
        parsed = urlsplit(url)
        port = parsed.port
        if (parsed.scheme == "http" and parsed.hostname in ("127.0.0.1", "localhost", "::1")
                and parsed.username is None and not parsed.query and not parsed.fragment
                and parsed.path in ("", "/") and port != 0):
            return ("::1" if parsed.hostname == "::1" else "127.0.0.1", port or 80)
    except ValueError:
        pass
    raise EvalError("仅支持本机 HTTP 地址，不能包含路径、账号或查询参数")


class LocalApi:
    def __init__(self, url, token):
        self.host, self.port = local_address(url)
        if not token or not token.isascii() or not token.isprintable() or " " in token:
            raise EvalError("请在环境变量 FOLIO_TOKEN 中提供登录令牌，不含 Bearer 前缀")
        self.token = token

    def request(self, method, path, params, chunk=None, timeout=30):
        # HTTPConnection 直连固定回环地址，不读取代理，不自动跟随重定向。每次请求独立连接。
        conn = http.client.HTTPConnection(self.host, self.port, timeout=timeout)
        headers = {"Authorization": "Bearer " + self.token}
        body = None
        if chunk is not None:
            boundary = secrets.token_hex(20)
            headers["Content-Type"] = "multipart/form-data; boundary=" + boundary
            body = (f'--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="part.bin"\r\n'
                    'Content-Type: application/octet-stream\r\n\r\n').encode() + chunk
            body += f"\r\n--{boundary}--\r\n".encode()
        try:
            conn.request(method, path + "?" + urlencode(params), body, headers)
            response = conn.getresponse()
            if path == "/analysis/ai" and response.status == 409:
                return 409, None
            if response.status != 200 and not (path == "/analysis/ai" and response.status == 202):
                raise EvalError(f"{path} HTTP {response.status}")
            raw = response.read(MAX_RESPONSE + 1)
            if len(raw) > MAX_RESPONSE:
                raise EvalError(f"{path} 响应超过大小限制")
            payload = json.loads(raw)
            if not isinstance(payload, dict) or payload.get("code") != 0:
                raise EvalError(f"{path} 业务响应失败")
            return response.status, payload.get("data")
        except (http.client.HTTPException, OSError, ValueError) as exc:
            raise EvalError(f"{path} 请求异常 {type(exc).__name__}") from None
        finally:
            conn.close()


def upload(api, path):
    if not path.is_file() or not 0 < (size := path.stat().st_size) <= 2 * 1024**3:
        raise EvalError("文件必须是非空本地视频，最大 2 GiB")
    chunks = math.ceil(size / CHUNK_BYTES)
    _, upload_id = api.request("POST", "/media/init-upload", {"filename": path.name, "totalChunks": chunks})
    if not isinstance(upload_id, str) or not upload_id:
        raise EvalError("未取得上传凭据")
    with path.open("rb") as stream:
        for index in range(chunks):
            part = stream.read(CHUNK_BYTES)
            if len(part) != min(size - index * CHUNK_BYTES, CHUNK_BYTES):
                raise EvalError("上传中的文件大小发生变化")
            api.request("POST", "/media/upload-chunk",
                        {"uploadId": upload_id, "totalChunks": chunks, "chunkIndex": index}, chunk=part)
    _, data = api.request("POST", "/media/complete-upload", {"uploadId": upload_id}, timeout=2160)
    if not isinstance(data, dict) or type(data.get("id")) is not int or data["id"] <= 0:
        raise EvalError("合并未返回视频 ID")
    return data["id"]


def start_ms(value):
    if not re.fullmatch(r"\d{1,7}(?::[0-5]\d){0,2}", value):
        raise argparse.ArgumentTypeError("章节起点请使用非负秒数、MM:SS 或 H:MM:SS")
    seconds = 0
    for part in value.split(":"):
        seconds = seconds * 60 + int(part)
    return seconds * 1000


def normalize(text):
    return "".join(unicodedata.normalize("NFKC", text).casefold().split())


def coverage(rows, starts, words):
    times = sorted({ms for ms, _ in rows})
    texts = [normalize(content) for _, content in rows]
    covered = []
    for i, start in enumerate(starts):
        end = starts[i + 1] if i + 1 < len(starts) else math.inf
        if any(start <= stamp < end for stamp in times):
            covered.append(start)
    matched = [word for word in words if any(normalize(word) in text for text in texts)]
    return {
        "evidence_count": len(rows), "timestamps_ms": times,
        "chapter_coverage": len(covered) / len(starts) if starts else None,
        "covered_chapters_ms": covered, "missed_chapters_ms": [s for s in starts if s not in covered],
        "keyword_coverage": len(matched) / len(words) if words else None,
        "matched_keywords": matched, "missed_keywords": [word for word in words if word not in matched],
    }


def cited_rows(timeline):
    for item in timeline["evidence"]:
        if not isinstance(item, dict):
            continue
        ms, source, text = item.get("timestampMs"), item.get("source"), item.get("content")
        if (type(ms) is int and ms >= 0 and source in ("ASR", "OCR", "ASR+OCR")
                and isinstance(text, str) and text.strip()):
            yield ms, text


def recap_rows(markdown):
    # 只读服务端分段回顾的原文摘录。普通段落中模型自行写出的时间戳不计入。
    in_section = False
    for line in markdown.splitlines():
        if line.startswith("## "):
            in_section = line == "## 分段回顾（原文摘录）"
        elif in_section:
            entry = re.fullmatch(r"- \[(\d{1,7}:[0-5]\d)] (?:语音|画面)「(.+)」", line)
            if entry and entry[2].strip():
                yield start_ms(entry[1]), entry[2]


def elapsed(start):
    return round((time.monotonic() - start) * 1000, 3)


def read(api, endpoint, params, timeout=30):
    _, data = api.request("GET", endpoint, params, timeout=timeout)
    if isinstance(data, dict):
        if endpoint == TIMELINE and isinstance(data.get("evidence"), list):
            return data
        if endpoint == STATUS and data.get("state") in ("NOT_STARTED", "QUEUED", "PROCESSING", "COMPLETED", "FAILED"):
            return data
    raise EvalError(endpoint + " 响应数据缺失")


def wait_for_report(api, params, args, result):
    deadline = time.monotonic() + args.timeout
    result["poll_count"] = 0
    while time.monotonic() < deadline:
        status = read(api, STATUS, params, timeout=min(30, max(0.01, deadline - time.monotonic())))
        result["poll_count"] += 1
        result["state"] = status["state"]
        if status["state"] == "COMPLETED":
            if not isinstance(status.get("result"), str) or not status["result"].strip():
                raise EvalError("分析完成但没有返回报告")
            result["report_warning"] = status.get("message") not in (None, "", "任务完成")
            return status["result"]
        if status["state"] == "FAILED":
            raise EvalError("分析任务失败，请查看后端日志")
        time.sleep(max(0, min(args.poll_interval, deadline - time.monotonic())))
    raise EvalError("等待分析超时，后台任务可能仍在执行")


def statistics(attempts):
    success = sorted(ms for ms, error in attempts if error is None)
    errors = len(attempts) - len(success)

    def percentile(q):
        return success[math.ceil(len(success) * q) - 1] if success else None

    return {
        "requests": len(attempts), "errors": errors, "error_rate": errors / len(attempts),
        "p50_ms": percentile(0.50), "p95_ms": percentile(0.95),
        "first_error": next((error for _, error in attempts if error), None),
    }


def load_test(api, params, count, concurrency):
    def probe(index):
        endpoint = STATUS if index % 2 == 0 else TIMELINE
        start = time.monotonic()
        try:
            data = read(api, endpoint, params, timeout=10)
            if endpoint == STATUS and data["state"] != "COMPLETED":
                raise EvalError("报告状态发生变化")
            return elapsed(start), None
        except EvalError as exc:
            return elapsed(start), str(exc)

    threads = min(count, concurrency)
    start = time.monotonic()
    with concurrent.futures.ThreadPoolExecutor(max_workers=threads) as pool:
        samples = list(pool.map(probe, range(count)))
    duration = elapsed(start)
    return {
        "concurrency": threads, "duration_ms": duration,
        "requests_per_second": round(1000 * count / duration, 2) if duration else None,
        "all": statistics(samples), "status": statistics(samples[::2]), "timeline": statistics(samples[1::2]),
    }


def evaluate(api, args, result):
    timings = result["latency_ms"] = {}
    started = time.monotonic()
    params = {"id": upload(api, args.file) if args.file else args.id, "goal": args.goal, "mode": args.mode}
    result["media_id"] = params["id"]
    timings["upload"] = elapsed(started) if args.file else None
    submitted = time.monotonic()
    status, _ = api.request("POST", "/analysis/ai", params)
    timings["submit"] = elapsed(submitted)
    result.update(submission_status=status, cache_hit=status == 200, joined_existing=status == 409)
    markdown = wait_for_report(api, params, args, result)
    timings["submit_to_completed"] = elapsed(submitted)
    reading = time.monotonic()
    timeline = read(api, TIMELINE, params)
    timings["timeline"] = elapsed(reading)
    timings["end_to_end"] = elapsed(started)
    result["incomplete_branches"] = timeline.get("incompleteBranches", [])
    cited, recap = list(cited_rows(timeline)), list(recap_rows(markdown))
    result["timeline"] = coverage(cited, args.chapter, args.keyword)
    result["recap"] = coverage(recap, args.chapter, args.keyword)
    result["combined"] = coverage(list(dict.fromkeys(cited + recap)), args.chapter, args.keyword)
    result["load"] = load_test(api, params, args.requests, args.concurrency) if args.requests else None
    result["ok"] = not result["load"] or not result["load"]["all"]["errors"]


def parse_args(argv):
    parser = argparse.ArgumentParser(description="本机 FOliO 视频评测，提交分析可能产生模型费用，脚本保留视频和报告。")
    media = parser.add_mutually_exclusive_group(required=True)
    media.add_argument("--id", type=int, help="视频库中的视频 ID")
    media.add_argument("--file", type=Path, help="本地视频文件，运行后保留在视频库")
    parser.add_argument("--base-url", default="http://127.0.0.1:9090")
    parser.add_argument("--mode", choices=("GENERAL", "LEARNING", "REVIEW", "CREATION"), default="GENERAL")
    parser.add_argument("--goal", default=GOAL)
    parser.add_argument("--chapter", action="append", type=start_ms, default=[], help="章节起点，可重复")
    parser.add_argument("--keyword", action="append", default=[], help="预期证据关键词，可重复")
    parser.add_argument("--requests", type=int, default=20, help="只读请求总数，0 关闭，2 至 500 启用")
    parser.add_argument("--concurrency", type=int, default=4, help="1 至 16 个线程")
    parser.add_argument("--timeout", type=int, default=3600, help="分析等待上限（秒）")
    parser.add_argument("--poll-interval", type=float, default=2, help="轮询间隔（秒）")
    parser.add_argument("--output", type=Path, help="另存 JSON，要求新文件名")
    args = parser.parse_args(argv)
    args.goal = args.goal.strip()
    if args.id is not None and args.id <= 0:
        parser.error("视频 ID 必须为正数")
    if not 1 <= len(args.goal) <= 500 or any(not word.strip() for word in args.keyword):
        parser.error("目标须为 1 至 500 字，关键词不能为空")
    if args.requests != 0 and not 2 <= args.requests <= 500 or not 1 <= args.concurrency <= 16:
        parser.error("总请求数须为 0 或 2 至 500，并发数须为 1 至 16")
    if not 1 <= args.timeout <= 86400 or not 0.1 <= args.poll_interval <= 60:
        parser.error("等待上限须为 1 至 86400 秒，轮询间隔须为 0.1 至 60 秒")
    args.chapter = sorted(set(args.chapter))
    args.keyword = list(dict.fromkeys(word.strip() for word in args.keyword))
    return args


def main(argv=None):
    args = parse_args(argv)
    result = {"ok": False, "started_utc": datetime.datetime.now(datetime.timezone.utc).isoformat(),
              "goal": args.goal, "mode": args.mode, "chapters_ms": args.chapter, "keywords": args.keyword}
    output = None
    try:
        api = LocalApi(args.base_url, os.environ.get("FOLIO_TOKEN", "").strip())
        if args.output:
            output = args.output.open("x", encoding="utf-8")
        print("将提交一次分析，可能产生模型费用。视频及报告会保留在本地 FOliO。", file=sys.stderr)
        evaluate(api, args, result)
    except EvalError as exc:
        result["error"] = str(exc)
    except FileExistsError:
        result["error"] = "输出文件已存在，请选择新文件名"
    except OSError as exc:
        result["error"] = "文件操作失败 " + type(exc).__name__
    report = json.dumps(result, ensure_ascii=False, indent=2)
    print(report)
    if output:
        with output:
            output.write(report + "\n")
    return 0 if result["ok"] else 1


if __name__ == "__main__":
    sys.exit(main())
