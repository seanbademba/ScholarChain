"""Voyage synchronous list embeddings over a fixed HTTPS endpoint."""
import json
import math
import os
from http.client import IncompleteRead
from urllib.error import HTTPError, URLError
from urllib.request import HTTPRedirectHandler, ProxyHandler, Request, build_opener

from . import common

MODEL = "voyage-4-lite"
DIMENSION = 256
URL = "https://api.voyageai.com/v1/embeddings"
FIELDS = {"version", "model", "inputType", "outputDimension", "texts"}
RESPONSE_LIMIT = 1024 * 1024


class _NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


def _request(payload, key, timeout):
    request = Request(
        URL,
        data=json.dumps(payload, separators=(",", ":")).encode("utf-8"),
        headers={"Authorization": f"Bearer {key}", "Content-Type": "application/json"},
        method="POST",
    )
    try:
        with build_opener(ProxyHandler({}), _NoRedirect()).open(request, timeout=timeout) as response:
            body = response.read(RESPONSE_LIMIT + 1)
    except HTTPError as error:
        try:
            raise common.status_failure(error.code, error.headers) from None
        finally:
            error.close()
    except URLError as error:
        code = "timeout" if isinstance(error.reason, TimeoutError) else "upstream_unavailable"
        raise common.Failure(code) from None
    except TimeoutError:
        raise common.Failure("timeout") from None
    except (OSError, IncompleteRead):
        raise common.Failure("upstream_unavailable") from None
    if len(body) > RESPONSE_LIMIT:
        raise common.Failure("bad_upstream_response")
    try:
        return json.loads(body.decode("utf-8"))
    except (ValueError, UnicodeError, RecursionError):
        raise common.Failure("bad_upstream_response") from None


def _result(body, count):
    try:
        if body["model"] != MODEL or not isinstance(body["data"], list) or len(body["data"]) != count:
            raise ValueError
        embeddings = [None] * count
        for row in body["data"]:
            index, vector = row["index"], row["embedding"]
            if (
                type(index) is not int or not 0 <= index < count or embeddings[index] is not None
                or not isinstance(vector, list) or len(vector) != DIMENSION
                or not all(type(value) in (int, float) and math.isfinite(value) for value in vector)
            ):
                raise ValueError
            embeddings[index] = vector
        tokens = common.nonnegative_int(body["usage"]["total_tokens"])
    except (TypeError, KeyError, ValueError, OverflowError):
        raise common.Failure("bad_upstream_response") from None
    return embeddings, tokens


def handler(event, _context):
    def run(deadline, metrics):
        common.exact_request(event, FIELDS)
        common.require_model(event, MODEL)
        if os.environ.get("ALLOWED_DIMENSION") != str(DIMENSION):
            raise common.Failure("config")
        if (
            event["inputType"] not in ("document", "query")
            or type(event["outputDimension"]) is not int or event["outputDimension"] != DIMENSION
        ):
            raise common.Failure("invalid_request")
        texts = event["texts"]
        if not isinstance(texts, list) or not 1 <= len(texts) <= 64:
            raise common.Failure("invalid_request")
        sizes = [common.utf8_size(text, "invalid_request") for text in texts]
        if any(not 1 <= size <= 16384 for size in sizes) or sum(sizes) > 512 * 1024:
            raise common.Failure("invalid_request")
        metrics["items"] = len(texts)
        key = common.secret()
        payload = {
            "model": MODEL, "input": texts, "input_type": event["inputType"],
            "output_dimension": DIMENSION,
        }
        body = common.retry(lambda timeout: _request(payload, key, timeout), deadline)
        embeddings, tokens = _result(body, len(texts))
        metrics["totalTokens"] = tokens
        return {"model": MODEL, "dimension": DIMENSION, "embeddings": embeddings, "usage": {"totalTokens": tokens}}

    return common.invoke("embed", MODEL, "totalTokens", run)
