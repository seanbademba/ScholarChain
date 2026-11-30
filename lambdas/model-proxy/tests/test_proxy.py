"""Run without AWS credentials, vendor credentials, or network access."""
import contextlib
import io
import logging
import json
import os
from http.client import IncompleteRead
from pathlib import Path
import socket
import sys
import time
import traceback
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch
from urllib.error import HTTPError, URLError

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))
from scholarchain_model_proxy import common, embed, synthesize

KEY = "synthetic-never-log-this-value"
ARN = "arn:aws:secretsmanager:us-east-1:000000000000:secret:test-only"
EMBED = {"version": 1, "model": embed.MODEL, "inputType": "document", "outputDimension": 256, "texts": ["a"]}
SYNTH = {"version": 1, "model": synthesize.MODEL, "system": "system", "factsJson": "{}", "maxTokens": 4096}


class BotoError(Exception):
    pass


class StatusError(Exception):
    def __init__(self, status, headers=None):
        super().__init__(KEY)
        self.status_code = status
        self.response = SimpleNamespace(headers=headers or {})


class ConnectionErrorStub(Exception):
    pass


class TimeoutErrorStub(ConnectionErrorStub):
    pass


class ResponseError(Exception):
    pass


def vector_reply(count=1):
    return {
        "model": embed.MODEL,
        "data": [{"index": i, "embedding": [i + 0.25] * 256} for i in range(count)],
        "usage": {"total_tokens": count},
    }


def message(reason="end_turn", parts=("valid",)):
    return SimpleNamespace(
        stop_reason=reason,
        content=[SimpleNamespace(type="text", text=text) for text in parts],
        usage=SimpleNamespace(input_tokens=11, output_tokens=9),
    )


class ProxyTests(unittest.TestCase):
    def setUp(self):
        self.secret_client = Mock()
        self.secret_client.get_secret_value.return_value = {"SecretString": KEY}
        self.boto_client = Mock(return_value=self.secret_client)
        self.create = Mock(return_value=message())
        sdk_client = SimpleNamespace(messages=SimpleNamespace(create=self.create))
        self.anthropic_client = Mock(return_value=contextlib.nullcontext(sdk_client))
        self.transport = Mock(return_value=contextlib.nullcontext(object()))
        modules = {
            "boto3": SimpleNamespace(client=self.boto_client),
            "botocore.config": SimpleNamespace(Config=dict),
            "botocore.exceptions": SimpleNamespace(BotoCoreError=BotoError, ClientError=BotoError),
            "anthropic": SimpleNamespace(
                Anthropic=self.anthropic_client, APITimeoutError=TimeoutErrorStub,
                APIConnectionError=ConnectionErrorStub, APIStatusError=StatusError,
                APIResponseValidationError=ResponseError,
            ),
            "httpx2": SimpleNamespace(Client=self.transport),
        }
        self.enterContext(patch.dict(sys.modules, modules))
        self.enterContext(patch.dict(os.environ, {
            "ALLOWED_MODEL": embed.MODEL,
            "ALLOWED_DIMENSION": "256",
            "PROVIDER_SECRET_ARN": ARN,
        }, clear=True))
        self.enterContext(patch.object(socket.socket, "connect", side_effect=AssertionError("network forbidden")))
        self.opener = Mock()
        self.enterContext(patch.object(embed, "build_opener", return_value=self.opener))
        self.wire_body(vector_reply())
        common._read_secret.cache_clear()
        self.addCleanup(common._read_secret.cache_clear)

    def wire_body(self, body):
        self.opener.open.return_value = io.BytesIO(json.dumps(body).encode())

    def call(self, handler, request):
        log = io.StringIO()
        with contextlib.redirect_stdout(log):
            result = handler(request, None)
        lines = log.getvalue().splitlines()
        self.assertEqual(len(lines), 1)
        self.assertNotIn(KEY, json.dumps(result) + log.getvalue())
        return result, json.loads(lines[0])

    def synthesis(self, request=None):
        os.environ["ALLOWED_MODEL"] = synthesize.MODEL
        return self.call(synthesize.handler, SYNTH if request is None else request)

    def check_error(self, call, code, retryable=False):
        result, log = call
        error = result["error"]
        self.assertEqual(set(result), {"version", "error"})
        self.assertEqual(result["version"], 1)
        self.assertEqual(set(error), {"code", "retryable", "message"})
        self.assertEqual((error["code"], error["retryable"]), (code, retryable))
        self.assertEqual(log["outcome"], code)
        self.assertNotIn(KEY, error["message"])

    def embed_http_error(self, status, retry_after=None):
        headers = {"retry-after": retry_after} if retry_after is not None else {}
        return HTTPError(embed.URL, status, KEY, headers, io.BytesIO(KEY.encode()))

    def test_embed_unknown_missing_and_version(self):
        for request in (None, [], dict(EMBED, extra=1), dict(EMBED, version=True), dict(EMBED, version=2),
                        dict(EMBED, version=1.0), {key: value for key, value in EMBED.items() if key != "texts"}):
            with self.subTest(request=type(request).__name__):
                self.check_error(self.call(embed.handler, request), "invalid_request")
        self.secret_client.get_secret_value.assert_not_called()

    def test_embed_invalid_model_dimension_and_direction(self):
        for fields in ({"model": KEY}, {"outputDimension": 512}, {"outputDimension": 256.0}, {"inputType": "other"}):
            with self.subTest(fields=fields.keys()):
                self.check_error(self.call(embed.handler, dict(EMBED, **fields)), "invalid_request")

    def test_embed_invalid_texts(self):
        for texts in ([], ["a"] * 65, "a", [""], [True], ["é" * 8192 + "a"], ["x" * 16384] * 32 + ["a"], ["\ud800"]):
            with self.subTest(shape=type(texts).__name__):
                self.check_error(self.call(embed.handler, dict(EMBED, texts=texts)), "invalid_request")

    def test_embed_text_count_and_byte_boundaries(self):
        self.wire_body(vector_reply(64))
        self.assertEqual(len(self.call(embed.handler, dict(EMBED, texts=["a"] * 64))[0]["embeddings"]), 64)
        self.wire_body(vector_reply(32))
        texts = ["é" * 8192] * 32
        self.assertEqual(len(self.call(embed.handler, dict(EMBED, texts=texts))[0]["embeddings"]), 32)

    def test_embed_wire_and_order(self):
        reply = vector_reply(2)
        reply["data"].reverse()
        self.wire_body(reply)
        result, log = self.call(embed.handler, dict(EMBED, inputType="query", texts=["secret test text", "b"]))
        request = self.opener.open.call_args.args[0]
        self.assertEqual(request.full_url, embed.URL)
        self.assertEqual(request.get_method(), "POST")
        self.assertEqual(request.get_header("Authorization"), f"Bearer {KEY}")
        self.assertEqual(json.loads(request.data), {
            "model": embed.MODEL, "input": ["secret test text", "b"], "input_type": "query",
            "output_dimension": 256,
        })
        self.assertEqual(result, {
            "version": 1, "model": embed.MODEL, "dimension": 256, "embeddings": [[.25] * 256, [1.25] * 256],
            "usage": {"totalTokens": 2},
        })
        self.assertEqual(log, {
            "fn": "embed", "model": embed.MODEL, "items": 2, "totalTokens": 2, "outputTokens": 0,
            "latencyMs": log["latencyMs"], "outcome": "ok",
        })
        self.assertIsInstance(log["latencyMs"], int)
        self.assertGreaterEqual(log["latencyMs"], 0)
        self.assertNotIn("secret test text", json.dumps(log))

    def test_embed_malformed_count_dimension_nan_and_index(self):
        def row(vector, index=0):
            return [{"index": index, "embedding": vector}]

        for body in (
            dict(vector_reply(), data=[]), dict(vector_reply(), data=row([0.25] * 255)),
            dict(vector_reply(), data=row([float("nan")] * 256)),
            dict(vector_reply(), data=row([True] * 256)),
            dict(vector_reply(), data=row([0.25] * 256, 1)),
            dict(vector_reply(), usage={"total_tokens": -1}),
            dict(vector_reply(), model=KEY),
        ):
            self.wire_body(body)
            self.check_error(self.call(embed.handler, EMBED), "bad_upstream_response")

    def test_embed_invalid_or_oversized_json_response(self):
        for body in (b"{", b" " * (embed.RESPONSE_LIMIT + 1)):
            self.opener.open.return_value = io.BytesIO(body)
            self.check_error(self.call(embed.handler, EMBED), "bad_upstream_response")

    def test_embed_429_then_success_honors_retry_after_cap(self):
        self.opener.open.side_effect = [
            self.embed_http_error(429, "100"), io.BytesIO(json.dumps(vector_reply()).encode()),
        ]
        with patch.object(common.time, "sleep") as sleep:
            self.assertEqual(self.call(embed.handler, EMBED)[0]["usage"], {"totalTokens": 1})
        sleep.assert_called_once_with(10.0)
        self.assertEqual(self.opener.open.call_count, 2)

    def test_embed_retryable_failures_stop_after_three_attempts(self):
        for status, error, code in (
            (429, None, "rate_limited"), (503, None, "upstream_unavailable"),
            (None, URLError(OSError(KEY)), "upstream_unavailable"),
            (None, IncompleteRead(KEY.encode()), "upstream_unavailable"),
            (None, URLError(TimeoutError(KEY)), "timeout"), (None, TimeoutError(KEY), "timeout"),
        ):
            with self.subTest(code=code, status=status):
                self.opener.open.reset_mock()
                self.opener.open.side_effect = [self.embed_http_error(status) if status else error for _ in range(3)]
                with patch.object(common.time, "sleep") as sleep:
                    self.check_error(self.call(embed.handler, EMBED), code, True)
                self.assertEqual(self.opener.open.call_count, 3)
                self.assertEqual(sleep.call_count, 2)

    def test_embed_nonretryable_status_and_redirect_handler(self):
        for status in (302, 403):
            self.opener.open.reset_mock()
            self.opener.open.side_effect = self.embed_http_error(status)
            self.check_error(self.call(embed.handler, EMBED), "upstream_rejected")
            self.assertEqual(self.opener.open.call_count, 1)
        self.assertIsNone(embed._NoRedirect().redirect_request())

    def test_total_deadline_interrupts_a_blocked_attempt(self):
        def stalled(*args, **kwargs):
            time.sleep(.5)

        self.opener.open.side_effect = stalled
        with patch.object(common, "TOTAL_SECONDS", .03):
            self.check_error(self.call(embed.handler, EMBED), "timeout", True)
        self.assertEqual(self.opener.open.call_count, 1)

    def test_missing_empty_or_unreadable_secret(self):
        for contents in ({}, {"SecretString": ""}, {"SecretString": "a\n"}):
            self.secret_client.get_secret_value.return_value = contents
            self.check_error(self.call(embed.handler, EMBED), "config")
        self.secret_client.get_secret_value.side_effect = BotoError(KEY)
        self.check_error(self.call(embed.handler, EMBED), "config")
        del os.environ["PROVIDER_SECRET_ARN"]
        self.check_error(self.call(embed.handler, EMBED), "config")
        self.opener.open.assert_not_called()

    def test_secret_cached_in_warm_container(self):
        for _ in range(2):
            self.wire_body(vector_reply())
            self.assertIn("embeddings", self.call(embed.handler, EMBED)[0])
        self.secret_client.get_secret_value.assert_called_once_with(SecretId=ARN)

    def test_misconfigured_model_or_dimension(self):
        with patch.dict(os.environ, {"ALLOWED_MODEL": KEY}):
            self.check_error(self.call(embed.handler, EMBED), "config")
        with patch.dict(os.environ, {"ALLOWED_DIMENSION": "512"}):
            self.check_error(self.call(embed.handler, EMBED), "config")
        self.secret_client.get_secret_value.assert_not_called()

    def test_synth_invalid_fields(self):
        for edits in (
            {"maxTokens": 0}, {"maxTokens": 4097}, {"maxTokens": False}, {"maxTokens": 5.0},
            {"model": KEY}, {"version": 2}, {"system": None}, {"factsJson": {}},
            {"system": "é" * 16384}, {"factsJson": "\ud800"}, {"unknown": 1},
        ):
            self.check_error(self.synthesis(dict(SYNTH, **edits)), "invalid_request")
        self.check_error(self.synthesis({key: value for key, value in SYNTH.items() if key != "system"}), "invalid_request")
        self.create.assert_not_called()

    def test_synth_accepted_input_limits(self):
        for limit in (1, 4096):
            result, _ = self.synthesis(dict(SYNTH, maxTokens=limit, system="é" * 16383))
            self.assertEqual(result["text"], "valid")
            self.assertEqual(self.create.call_args.kwargs["max_tokens"], limit)

    def test_synth_wire_and_concatenates_text_only(self):
        reply = message(parts=("one", "two"))
        reply.content.insert(1, SimpleNamespace(type="thinking", text=KEY))
        self.create.return_value = reply
        result, log = self.synthesis()
        self.assertEqual(result, {
            "version": 1, "model": synthesize.MODEL, "text": "onetwo", "stopReason": "end_turn",
            "usage": {"inputTokens": 11, "outputTokens": 9},
        })
        self.assertEqual(log, {
            "fn": "synthesize", "model": synthesize.MODEL, "items": 1, "inputTokens": 11,
            "outputTokens": 9, "latencyMs": log["latencyMs"], "outcome": "ok",
        })
        self.assertNotIn("onetwo", json.dumps(log))
        self.assertEqual(self.anthropic_client.call_args.kwargs["base_url"], synthesize.BASE_URL)
        self.assertEqual(self.anthropic_client.call_args.kwargs["max_retries"], 0)
        self.transport.assert_called_once_with(follow_redirects=False, trust_env=False)
        arguments = self.create.call_args.kwargs
        timeout = arguments.pop("timeout")
        self.assertGreater(timeout, 0)
        self.assertGreater(timeout, common.ATTEMPT_SECONDS)
        self.assertLessEqual(timeout, common.TOTAL_SECONDS)
        self.assertEqual(arguments, {
            "model": synthesize.MODEL, "max_tokens": 4096, "system": "system",
            "messages": [{"role": "user", "content": "{}"}], "output_config": {"effort": "low"},
        })

    def test_synth_max_tokens_boundary_and_refusal(self):
        self.create.return_value = message("max_tokens", ("é" * 20480,))
        self.assertEqual(self.synthesis()[0]["stopReason"], "max_tokens")
        self.create.return_value = message(parts=("é" * 20480, "x"))
        self.check_error(self.synthesis(), "bad_upstream_response")
        self.create.return_value = message("refusal", (KEY,))
        self.check_error(self.synthesis(), "refusal")

    def test_synth_rate_limit_and_connection_failures_never_retry(self):
        for error, code, retryable in (
            (StatusError(429, {"retry-after": "1"}), "rate_limited", True),
            (StatusError(500), "upstream_unavailable", True),
            (ConnectionErrorStub(KEY), "upstream_unavailable", True),
            (TimeoutErrorStub(KEY), "timeout", True),
            (StatusError(401), "upstream_rejected", False),
            (ResponseError(KEY), "bad_upstream_response", False),
            (json.JSONDecodeError(KEY, KEY, 0), "bad_upstream_response", False),
            (UnicodeError(KEY), "bad_upstream_response", False),
        ):
            self.create.reset_mock()
            self.create.side_effect = error
            self.check_error(self.synthesis(), code, retryable)
            self.create.assert_called_once()

    def test_synth_rejects_ambient_sdk_custom_headers(self):
        with patch.dict(os.environ, {"ANTHROPIC_CUSTOM_HEADERS": f"x-api-key: {KEY}"}):
            self.check_error(self.synthesis(), "config")
        self.secret_client.get_secret_value.assert_not_called()
        self.create.assert_not_called()

    def test_synth_rejects_bad_usage_unexpected_stop_and_key_echo(self):
        for reply in (message(parts=(KEY[:5], KEY[5:])), message("tool_use"), message(parts=("",)),
                      SimpleNamespace(stop_reason="end_turn", content=message().content, usage=None)):
            self.create.return_value = reply
            self.check_error(self.synthesis(), "bad_upstream_response")

    def test_dependency_debug_logs_are_suppressed_and_logging_is_restored(self):
        stream = io.StringIO()
        logger = logging.getLogger("botocore.endpoint")
        listener = logging.StreamHandler(stream)
        previous_level = logger.level
        previous_propagate = logger.propagate
        previous_disable = logging.root.manager.disable
        logger.setLevel(logging.DEBUG)
        logger.propagate = False
        logger.addHandler(listener)
        self.addCleanup(logger.removeHandler, listener)
        self.addCleanup(logger.setLevel, previous_level)
        self.addCleanup(setattr, logger, "propagate", previous_propagate)
        self.addCleanup(logging.disable, previous_disable)
        logging.disable(logging.NOTSET)

        def read_secret(**kwargs):
            logger.debug("SecretString %s", KEY)
            return {"SecretString": KEY}

        self.secret_client.get_secret_value.side_effect = read_secret
        self.assertIn("embeddings", self.call(embed.handler, EMBED)[0])
        logger.debug("logging restored")
        self.assertEqual(stream.getvalue(), "logging restored\n")

    def test_unexpected_exception_is_a_sanitized_function_error(self):
        self.create.side_effect = RuntimeError(KEY)
        os.environ["ALLOWED_MODEL"] = synthesize.MODEL
        log = io.StringIO()
        with contextlib.redirect_stdout(log):
            try:
                synthesize.handler(SYNTH, None)
            except RuntimeError as error:
                diagnostic = "".join(traceback.format_exception(error))
            else:
                self.fail("unexpected exception did not propagate")
        self.assertNotIn(KEY, diagnostic + log.getvalue())
        self.assertEqual(json.loads(log.getvalue())["outcome"], "internal")


if __name__ == "__main__":
    unittest.main()
