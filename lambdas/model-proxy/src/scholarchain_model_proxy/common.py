"""Shared wire validation, secret access, retries and sanitized logging."""
import json
import logging
import os
import random
import signal
import time
from datetime import timezone
from email.utils import parsedate_to_datetime
from functools import lru_cache
from math import isfinite

TOTAL_SECONDS = 44.0
ATTEMPT_SECONDS = 8.0

ERRORS = {
    "invalid_request": (False, "invalid request"),
    "config": (False, "provider configuration unavailable"),
    "rate_limited": (True, "provider rate limited"),
    "upstream_unavailable": (True, "provider unavailable"),
    "timeout": (True, "provider deadline exceeded"),
    "upstream_rejected": (False, "provider rejected request"),
    "refusal": (False, "provider refused request"),
    "bad_upstream_response": (False, "invalid provider response"),
}


class Failure(Exception):
    def __init__(self, code, retry_after=None):
        super().__init__(code)
        self.code = code
        self.retry_after = retry_after


class _DeadlineExpired(BaseException):
    """Abort blocking code, including libraries that catch Exception."""


def _alarm(_number, _frame):
    raise _DeadlineExpired()


def exact_request(event, fields):
    if (
        not isinstance(event, dict) or event.keys() != fields
        or type(event["version"]) is not int or event["version"] != 1
    ):
        raise Failure("invalid_request")


def utf8_size(value, code):
    if not isinstance(value, str):
        raise Failure(code)
    try:
        return len(value.encode("utf-8"))
    except UnicodeError:
        raise Failure(code) from None


def nonnegative_int(value):
    if type(value) is not int or value < 0:
        raise Failure("bad_upstream_response")
    return value


def require_model(event, fixed):
    if os.environ.get("ALLOWED_MODEL") != fixed:
        raise Failure("config")
    if event["model"] != fixed:
        raise Failure("invalid_request")


@lru_cache(maxsize=1)
def _read_secret(arn):
    import boto3
    from botocore.config import Config
    from botocore.exceptions import BotoCoreError, ClientError

    try:
        client = boto3.client(
            "secretsmanager",
            config=Config(connect_timeout=3, read_timeout=5, retries={"total_max_attempts": 1}),
        )
        response = client.get_secret_value(SecretId=arn)
    except (BotoCoreError, ClientError):
        raise Failure("config") from None
    key = response.get("SecretString")
    if not isinstance(key, str) or not key or not all("!" <= char <= "~" for char in key):
        raise Failure("config")
    return key


def secret():
    arn = os.environ.get("PROVIDER_SECRET_ARN")
    if not arn or not arn.strip():
        raise Failure("config")
    return _read_secret(arn)


def status_failure(status, headers):
    if status == 429 or 500 <= status <= 599:
        code = "rate_limited" if status == 429 else "upstream_unavailable"
        return Failure(code, headers.get("retry-after") if headers is not None else None)
    return Failure("upstream_rejected")


def _retry_delay(value):
    if value is None:
        return 0.0
    try:
        delay = float(value)
    except (TypeError, ValueError):
        try:
            instant = parsedate_to_datetime(value)
            if instant.tzinfo is None:
                instant = instant.replace(tzinfo=timezone.utc)
            delay = instant.timestamp() - time.time()
        except (TypeError, ValueError, OverflowError):
            return 0.0
    return min(10.0, max(0.0, delay)) if isfinite(delay) else 0.0


def retry(call, deadline):
    for attempt in range(3):
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            raise Failure("timeout")
        try:
            return call(min(ATTEMPT_SECONDS, remaining))
        except Failure as error:
            if not ERRORS[error.code][0] or attempt == 2:
                raise
            delay = max(_retry_delay(error.retry_after), (0.5 * 2**attempt) + random.uniform(0, 0.25))
            if delay >= deadline - time.monotonic():
                raise Failure("timeout") from None
            time.sleep(delay)


def invoke(fn, model, token_field, action):
    started = time.monotonic()
    metrics = {"items": 0, token_field: 0, "outputTokens": 0}
    outcome = "internal"
    # Lambda runs handlers on the main thread. The alarm also covers sockets that
    # would otherwise keep resetting their per-operation read timeout.
    previous_handler = signal.signal(signal.SIGALRM, _alarm)
    previous_timer = signal.setitimer(signal.ITIMER_REAL, TOTAL_SECONDS)
    previous_logging = logging.root.manager.disable
    try:
        # SDK diagnostics can include payloads and SecretString at debug level.
        logging.disable(logging.CRITICAL)
        result = action(started + TOTAL_SECONDS, metrics)
        outcome = "ok"
        return {"version": 1, **result}
    except (_DeadlineExpired, Failure) as error:
        outcome = "timeout" if isinstance(error, _DeadlineExpired) else error.code
        retryable, message = ERRORS[outcome]
        return {"version": 1, "error": {"code": outcome, "retryable": retryable, "message": message}}
    except Exception:
        # Lambda logs exceptions. Suppress upstream diagnostics and exception chaining.
        raise RuntimeError("unexpected model proxy failure") from None
    finally:
        signal.setitimer(signal.ITIMER_REAL, 0)
        signal.signal(signal.SIGALRM, previous_handler)
        logging.disable(previous_logging)
        elapsed = time.monotonic() - started
        if previous_timer[0] > 0:
            signal.setitimer(
                signal.ITIMER_REAL, max(1e-6, previous_timer[0] - elapsed), previous_timer[1]
            )
        print(json.dumps({
            "fn": fn, "model": model, **metrics,
            "latencyMs": max(0, int(elapsed * 1000)), "outcome": outcome,
        }, separators=(",", ":")))
