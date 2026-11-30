"""Direct Anthropic Messages API through the official Python SDK."""
import os
import time
from json import JSONDecodeError

from . import common

MODEL = "claude-haiku-5-5"
BASE_URL = "https://api.anthropic.com"
FIELDS = {"version", "model", "system", "factsJson", "maxTokens"}


def _request(client, event, timeout, sdk):
    try:
        return client.messages.create(
            model=MODEL,
            max_tokens=event["maxTokens"],
            system=event["system"],
            messages=[{"role": "user", "content": event["factsJson"]}],
            output_config={"effort": "low"},
            timeout=timeout,
        )
    except sdk.APITimeoutError:
        raise common.Failure("timeout") from None
    except sdk.APIConnectionError:
        raise common.Failure("upstream_unavailable") from None
    except sdk.APIStatusError as error:
        raise common.status_failure(error.status_code, error.response.headers) from None
    except (sdk.APIResponseValidationError, JSONDecodeError, UnicodeError):
        raise common.Failure("bad_upstream_response") from None


def _result(message, key):
    reason = getattr(message, "stop_reason", None)
    if reason == "refusal":
        raise common.Failure("refusal")
    if reason not in ("end_turn", "max_tokens"):
        raise common.Failure("bad_upstream_response")
    content = getattr(message, "content", None)
    if not isinstance(content, list):
        raise common.Failure("bad_upstream_response")
    parts = []
    size = 0
    for block in content:
        if getattr(block, "type", None) == "text":
            text = getattr(block, "text", None)
            size += common.utf8_size(text, "bad_upstream_response")
            if size > 40 * 1024:
                raise common.Failure("bad_upstream_response")
            parts.append(text)
    text = "".join(parts)
    if not text or key in text:
        raise common.Failure("bad_upstream_response")
    usage = getattr(message, "usage", None)
    return text, reason, {
        "inputTokens": common.nonnegative_int(getattr(usage, "input_tokens", None)),
        "outputTokens": common.nonnegative_int(getattr(usage, "output_tokens", None)),
    }


def handler(event, _context):
    def run(deadline, metrics):
        common.exact_request(event, FIELDS)
        common.require_model(event, MODEL)
        if type(event["maxTokens"]) is not int or not 1 <= event["maxTokens"] <= 4096:
            raise common.Failure("invalid_request")
        size = sum(common.utf8_size(event[field], "invalid_request") for field in ("system", "factsJson"))
        if size > 32 * 1024:
            raise common.Failure("invalid_request")
        metrics["items"] = 1
        if "ANTHROPIC_CUSTOM_HEADERS" in os.environ:
            # The SDK would otherwise merge ambient headers into the request.
            raise common.Failure("config")
        key = common.secret()
        import anthropic
        import httpx2

        # Prevent a vendor redirect or ambient proxy from receiving the key.
        with httpx2.Client(follow_redirects=False, trust_env=False) as transport:
            with anthropic.Anthropic(
                api_key=key, base_url=BASE_URL, max_retries=0, http_client=transport,
            ) as client:
                # v1.1 leaves any synthesis re-ask to the application.
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    raise common.Failure("timeout")
                response = _request(client, event, remaining, anthropic)
        text, reason, usage = _result(response, key)
        metrics.update(usage)
        return {"model": MODEL, "text": text, "stopReason": reason, "usage": usage}

    return common.invoke("synthesize", MODEL, "inputTokens", run)
