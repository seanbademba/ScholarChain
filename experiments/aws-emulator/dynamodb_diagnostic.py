"""Compare cold and warm DynamoDB DescribeTable over verified loopback TLS."""
import datetime
import hashlib
import hmac
import http.client
import json
import os
import re
import ssl
import sys
import time

HOST = "127.0.0.1"
PORT = 9297
REGION = "us-east-1"
CLIENT_TIMEOUT = 8


def encoded(data):
    return json.dumps(data, separators=(",", ":"))


def line(data):
    print(encoded(data), flush=True)


def schema(table, indexed):
    item = {
        "TableName": table, "BillingMode": "PAY_PER_REQUEST",
        "AttributeDefinitions": [{"AttributeName": "id", "AttributeType": "S"}],
        "KeySchema": [{"AttributeName": "id", "KeyType": "HASH"}],
    }
    if indexed:
        item["AttributeDefinitions"].extend([
            {"AttributeName": "workShard", "AttributeType": "S"},
            {"AttributeName": "dueEpochMillis", "AttributeType": "N"},
        ])
        item["GlobalSecondaryIndexes"] = [{
            "IndexName": "due",
            "KeySchema": [{"AttributeName": "workShard", "KeyType": "HASH"},
                          {"AttributeName": "dueEpochMillis", "KeyType": "RANGE"}],
            "Projection": {"ProjectionType": "ALL"},
        }]
    return item


def status(operation, decoded):
    if operation == "CreateTable":
        table = decoded.get("TableDescription", {})
    else:
        table = decoded.get("Table", {})
    return {
        "table_status": table.get("TableStatus"),
        "index_status": next((item.get("IndexStatus") for item in table.get("GlobalSecondaryIndexes", [])
                              if item.get("IndexName") == "due"), None),
        "service_error": decoded.get("__type"),
        "service_error_message": decoded.get("message"),
    }


def cli_round(aws, evidence, run_id, redact):
    table = f"bonus-wire-{run_id}-cli"
    rows = []
    arm_start = time.monotonic()
    for operation, args in (
        ("CreateTable", ["create-table", "--cli-input-json", encoded(schema(table, True))]),
        ("DescribeTable", ["describe-table", "--table-name", table]),
        ("DescribeTable", ["describe-table", "--table-name", table]),
    ):
        began = time.monotonic()
        result = aws("dynamodb", *args)
        rows.append({
            "arm": "cli-fresh", "operation": operation, "elapsed_ms": round((time.monotonic() - began) * 1000),
            "arm_elapsed_before_ms": round((began - arm_start) * 1000),
            "exit_code": result.returncode,
            **(status(operation, json.loads(result.stdout)) if not result.returncode
               else {"error": redact(result.stderr.strip())}),
        })
        if result.returncode and operation == "CreateTable":
            break
    with (evidence / "dynamodb-cli-diagnostic.jsonl").open("x", encoding="utf-8") as stream:
        stream.writelines(encoded(row) + "\n" for row in rows)


def _sign(key, secret, operation, body):
    instant = datetime.datetime.now(datetime.timezone.utc)
    timestamp = instant.strftime("%Y%m%dT%H%M%SZ")
    day = timestamp[:8]
    digest = hashlib.sha256(body).hexdigest()
    headers = {
        "content-type": "application/x-amz-json-1.0",
        "host": f"{HOST}:{PORT}",
        "x-amz-content-sha256": digest,
        "x-amz-date": timestamp,
        "x-amz-target": f"DynamoDB_20120810.{operation}",
    }
    names = ";".join(headers)
    canonical = "\n".join(f"{name}:{value}" for name, value in headers.items())
    request_hash = hashlib.sha256(f"POST\n/\n\n{canonical}\n\n{names}\n{digest}".encode()).hexdigest()
    scope = f"{day}/{REGION}/dynamodb/aws4_request"

    def mac(signing_key, value):
        return hmac.digest(signing_key, value.encode("ascii"), "sha256")

    signing_key = mac(mac(mac(mac(("AWS4" + secret).encode("ascii"), day), REGION), "dynamodb"), "aws4_request")
    signature = mac(signing_key, f"AWS4-HMAC-SHA256\n{timestamp}\n{scope}\n{request_hash}").hex()
    headers["authorization"] = (f"AWS4-HMAC-SHA256 Credential={key}/{scope}, "
                                f"SignedHeaders={names}, Signature={signature}")
    return headers


def request(conn, arm, operation, body, arm_start, key, secret):
    before = conn.sock
    began = time.monotonic()
    payload = encoded(body).encode("utf-8")
    row = {
        "arm": arm, "operation": operation, "table": body["TableName"],
        "arm_elapsed_before_ms": round((began - arm_start) * 1000),
        "had_existing_socket": before is not None,
    }
    try:
        conn.request("POST", "/", payload, _sign(key, secret, operation, payload))
        row["used_existing_socket"] = before is not None and before is conn.sock
        with conn.getresponse() as response:
            response_body = response.read(32769)
            if len(response_body) > 32768:
                raise ValueError("response larger than fixture bound")
            row.update({"http_status": response.status, **status(operation, json.loads(response_body))})
        if conn.sock:
            row["tls_version"] = conn.sock.version()
    except (OSError, http.client.HTTPException, ValueError) as error:
        row.update({"client_error": type(error).__name__, "client_error_message": str(error)})
        conn.close()
    row["elapsed_ms"] = round((time.monotonic() - began) * 1000)
    line(row)
    return row


def python_round(run_id):
    if os.environ.get("SCHOLARCHAIN_EMULATOR_STS_ARN") != "arn:aws:iam::000000000000:user/emulator":
        raise SystemExit("the isolated launcher must verify emulator STS before the wire diagnostic")
    key = os.environ.get("AWS_ACCESS_KEY_ID", "")
    secret = os.environ.get("AWS_SECRET_ACCESS_KEY", "")
    if not re.fullmatch(r"EMULATOR[A-F0-9]{12}", key) or not re.fullmatch(r"[A-F0-9]{40}", secret):
        raise SystemExit("the wire diagnostic accepts only pinned-emulator credentials")
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    context.minimum_version = ssl.TLSVersion.TLSv1_2
    context.load_verify_locations(cafile=os.environ["AWS_CA_BUNDLE"])

    def connect():
        return http.client.HTTPSConnection(HOST, PORT, timeout=CLIENT_TIMEOUT, context=context)

    for sustained in (False, True):
        arm = "python-reused" if sustained else "python-fresh"
        arm_start = time.monotonic()
        table = f"bonus-wire-{run_id}-{'reuse' if sustained else 'fresh'}"
        sequence = [("CreateTable", schema(table, True))]
        if sustained:
            sequence += [("CreateTable", schema(f"{table}-{ordinal}", False)) for ordinal in range(5)]
        sequence += [("DescribeTable", {"TableName": table})] * 2
        conn = connect()
        try:
            for operation, body in sequence:
                row = request(conn, arm, operation, body, arm_start, key, secret)
                if not sustained:
                    conn.close()
                if operation == "CreateTable" and row.get("http_status") != 200:
                    break
        finally:
            conn.close()


if __name__ == "__main__":
    if len(sys.argv) != 2 or len(sys.argv[1]) != 12 or not all(c in "0123456789abcdef" for c in sys.argv[1]):
        raise SystemExit("expected the isolated launcher’s 12-character run identifier")
    python_round(sys.argv[1])
