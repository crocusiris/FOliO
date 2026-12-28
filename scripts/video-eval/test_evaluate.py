import contextlib
import io
import json
import os
from pathlib import Path
import tempfile
import threading
import time
import unittest
from unittest.mock import Mock, call, patch
from urllib.parse import parse_qs, urlsplit

import evaluate as ev


class RequestTests(unittest.TestCase):
    def test_only_exact_loopback_hosts_are_used(self):
        self.assertEqual(("127.0.0.1", 9090), ev.local_address("http://localhost:9090/"))
        self.assertEqual(("::1", 9091), ev.local_address("http://[::1]:9091"))
        for url in ("http://127.0.0.1@site.example", "http://site.example@127.0.0.1",
                    "http://127.0.0.1:9090/path", "http://localhost.example", "https://example.org",
                    "file:///tmp/file", "http://localhost?x=y", "http://localhost:99999", "http://["):
            with self.subTest(url=url), self.assertRaises(ev.EvalError):
                ev.LocalApi(url, "token")

    @patch("evaluate.http.client.HTTPConnection")
    def test_rejects_redirect_without_following_or_leaking_credentials(self, connection):
        connection.return_value.getresponse.return_value.status = 307
        api = ev.LocalApi("http://localhost:9090", "secret")
        with self.assertRaisesRegex(ev.EvalError, r"^/analysis/ai HTTP 307$"):
            api.request("POST", "/analysis/ai", {"goal": "索引"})
        connection.assert_called_once_with("127.0.0.1", 9090, timeout=30)
        request = connection.return_value.request
        self.assertEqual(1, request.call_count)
        method, target, body, headers = request.call_args.args
        self.assertEqual("POST", method)
        self.assertEqual(["索引"], parse_qs(urlsplit(target).query)["goal"])
        self.assertNotIn("secret", target)
        self.assertIsNone(body)
        self.assertEqual("Bearer secret", headers["Authorization"])
        connection.return_value.close.assert_called_once()

    @patch("evaluate.http.client.HTTPConnection")
    def test_real_wire_format_chunking_with_mocked_transport(self, connection):
        replies = []
        for data in ("upload-id", None, None, {"id": 7}):
            response = Mock(status=200)
            response.read.return_value = json.dumps({"code": 0, "data": data}).encode()
            replies.append(response)
        connection.return_value.getresponse.side_effect = replies
        api = ev.LocalApi("http://127.0.0.1:9090", "token")
        with tempfile.TemporaryDirectory() as tmp, patch("evaluate.CHUNK_BYTES", 3):
            path = Path(tmp, "测试 视频.mp4")
            path.write_bytes(b"12345")
            self.assertEqual(7, ev.upload(api, path))
        requests = connection.return_value.request.call_args_list
        self.assertEqual(["/media/init-upload", "/media/upload-chunk", "/media/upload-chunk",
                          "/media/complete-upload"], [urlsplit(r.args[1]).path for r in requests])
        self.assertEqual(["测试 视频.mp4"], parse_qs(urlsplit(requests[0].args[1]).query)["filename"])
        for index, chunk in enumerate((b"123", b"45")):
            _, target, body, headers = requests[index + 1].args
            self.assertEqual({"uploadId": ["upload-id"], "totalChunks": ["2"], "chunkIndex": [str(index)]},
                             parse_qs(urlsplit(target).query))
            boundary = headers["Content-Type"].split("boundary=")[1].encode()
            self.assertIn(b'name="file"', body)
            self.assertIn(b"\r\n\r\n" + chunk + b"\r\n--" + boundary + b"--\r\n", body)

    @patch("evaluate.http.client.HTTPConnection")
    def test_error_response_never_echoed(self, connection):
        response = connection.return_value.getresponse.return_value
        response.status = 200
        response.read.return_value = b'{"code": 300, "message": "sensitive response"}'
        with self.assertRaisesRegex(ev.EvalError, "^/analysis/timeline 业务响应失败$"):
            ev.LocalApi("http://localhost", "token").request("GET", ev.TIMELINE, {})


class CoverageTests(unittest.TestCase):
    def test_chapters_are_half_open_and_count_nonempty_timestamped_evidence_only(self):
        rows = list(ev.cited_rows({"evidence": [
            {"timestampMs": 300000, "source": "ASR", "content": "事务 的 原子性"},
            {"timestampMs": 300000, "source": "OCR", "content": "ＡＣＩＤ"},
            {"timestampMs": 0, "source": "UNKNOWN", "content": "第一章"},
            {"timestampMs": 0, "source": "OCR", "content": " "},
            {"timestampMs": -1, "source": "ASR", "content": "索引"},
            {"timestampMs": 600000, "source": "OCR", "claim": "不能使用结论代替证据"}
        ]}))
        report = ev.coverage(rows, [0, 300000, 600000], ["索引", "事务的原子性", "acid"])
        self.assertEqual([300000], report["timestamps_ms"])
        self.assertEqual([0, 600000], report["missed_chapters_ms"])
        self.assertEqual(1 / 3, report["chapter_coverage"])
        self.assertEqual(2 / 3, report["keyword_coverage"])
        self.assertEqual(["索引"], report["missed_keywords"])

    def test_no_expectations_give_null_rates(self):
        result = ev.coverage([], [], [])
        self.assertIsNone(result["chapter_coverage"])
        self.assertIsNone(result["keyword_coverage"])

    def test_does_not_scrape_untrusted_timestamps_outside_recap(self):
        text = """## 核心结论
- [00:00] 语音「无关时间」
## 分段回顾（原文摘录）
- [05:00] 语音「索引」
- [70:12] 画面「事务」
## 建议
- [10:00] 语音「不得计入」"""
        self.assertEqual([(300000, "索引"), (4212000, "事务")], list(ev.recap_rows(text)))

    def test_parser_sorts_deduplicates_and_bounds_the_load(self):
        args = ev.parse_args(["--id", "2", "--chapter", "1:00:00", "--chapter", "05:00",
                              "--chapter", "300", "--chapter", "00:00"])
        self.assertEqual([0, 300000, 3600000], args.chapter)
        for flags in (["--chapter", "00:72"], ["--concurrency", "17"], ["--requests", "501"],
                      ["--requests", "1"], ["--poll-interval", "nan"], ["--file", "video.mp4"]):
            with self.subTest(flags=flags), contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit):
                ev.parse_args(["--id", "2", *flags])


class FlowTests(unittest.TestCase):
    @patch("evaluate.time.sleep")
    def test_accepted_cached_and_joined_jobs_preserve_distinct_metrics(self, sleep):
        for status in (200, 202, 409):
            api = Mock()
            markdown = "## 分段回顾（原文摘录）\n- [05:00] 画面「事务」"
            api.request.side_effect = [
                (status, None), (200, {"state": "QUEUED"}), (200, {"state": "PROCESSING"}),
                (200, {"state": "COMPLETED", "result": markdown, "message": "部分解析不完整"}),
                (200, {"evidence": [{"timestampMs": 0, "content": "索引", "source": "ASR"}],
                       "incompleteBranches": ["OCR"]}),
            ]
            args = ev.parse_args(["--id", "7", "--chapter", "00:00", "--chapter", "05:00",
                                  "--keyword", "事务", "--requests", "0"])
            result = {}
            ev.evaluate(api, args, result)
            self.assertEqual(call("POST", "/analysis/ai", {"id": 7, "goal": ev.GOAL, "mode": "GENERAL"}),
                             api.request.call_args_list[0])
            self.assertTrue(result["ok"])
            self.assertEqual(3, result["poll_count"])
            self.assertEqual(status == 200, result["cache_hit"])
            self.assertEqual(status == 409, result["joined_existing"])
            self.assertEqual(0.5, result["timeline"]["chapter_coverage"])
            self.assertEqual(0.5, result["recap"]["chapter_coverage"])
            self.assertEqual(1, result["combined"]["chapter_coverage"])
            self.assertEqual(1, result["combined"]["keyword_coverage"])
            self.assertTrue(result["report_warning"])
            self.assertEqual(["OCR"], result["incomplete_branches"])
            self.assertIsNone(result["load"])

    def test_failures_do_not_resubmit_or_stress(self):
        api = Mock()
        api.request.side_effect = [(202, None), (200, {"state": "FAILED"})]
        with self.assertRaisesRegex(ev.EvalError, "分析任务失败"):
            ev.evaluate(api, ev.parse_args(["--id", "3"]), {})
        self.assertEqual(2, api.request.call_count)

    @patch("evaluate.time.monotonic", side_effect=[0, 0, 0.5, 1, 1])
    def test_wait_is_bounded(self, _):
        api = Mock()
        api.request.return_value = (200, {"state": "QUEUED"})
        with self.assertRaisesRegex(ev.EvalError, "超时"):
            ev.wait_for_report(api, {}, ev.parse_args(["--id", "3", "--timeout", "1"]), {})
        self.assertEqual(1, api.request.call_count)

    def test_nearest_rank_latency_excludes_errors(self):
        stats = ev.statistics([(i, None) for i in range(1, 21)] + [(800, "timeout")])
        self.assertEqual(10, stats["p50_ms"])
        self.assertEqual(19, stats["p95_ms"])
        self.assertEqual(1 / 21, stats["error_rate"])

    def test_load_is_bounded_get_only_and_includes_error_rates(self):
        lock = threading.Lock()
        active = peak = 0

        def request(method, endpoint, params, timeout):
            nonlocal active, peak
            self.assertEqual("GET", method)
            self.assertIn(endpoint, (ev.STATUS, ev.TIMELINE))
            with lock:
                active += 1
                peak = max(active, peak)
            time.sleep(0.002)
            with lock:
                active -= 1
            if endpoint == ev.TIMELINE:
                raise ev.EvalError("模拟超时")
            return 200, {"state": "COMPLETED"}

        api = Mock()
        api.request.side_effect = request
        stats = ev.load_test(api, {"id": 3}, 16, 3)
        self.assertLessEqual(peak, 3)
        self.assertEqual(16, api.request.call_count)
        self.assertEqual(0.5, stats["all"]["error_rate"])
        self.assertEqual(8, stats["status"]["requests"])
        self.assertIsNone(stats["timeline"]["p95_ms"])

    @patch("evaluate.http.client.HTTPConnection")
    def test_output_is_json_no_token_and_existing_paths_are_safe(self, connection):
        response = connection.return_value.getresponse.return_value
        response.status = 401
        with tempfile.TemporaryDirectory() as tmp, patch.dict(os.environ, {"FOLIO_TOKEN": "secret"}):
            path = Path(tmp, "result.json")
            argv = ["--id", "2", "--output", str(path)]
            with contextlib.redirect_stdout(io.StringIO()) as out, contextlib.redirect_stderr(io.StringIO()) as err:
                self.assertEqual(1, ev.main(argv))
                self.assertNotIn("secret", out.getvalue() + err.getvalue())
                self.assertEqual(json.loads(out.getvalue()), json.loads(path.read_text(encoding="utf-8")))
                self.assertEqual(1, ev.main(argv))
                self.assertIn("HTTP 401", path.read_text(encoding="utf-8"))
                self.assertEqual(1, connection.call_count)


if __name__ == "__main__":
    unittest.main()
