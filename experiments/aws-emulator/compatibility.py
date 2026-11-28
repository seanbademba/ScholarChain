"""Fixed synthetic, bounded service checks for the separately secured launcher."""
import base64
import hashlib
import json
import re
import subprocess
import time
from urllib.parse import urlsplit


def encoded(value):
    return json.dumps(value, separators=(",", ":"))


class Finding(Exception):
    def __init__(self, classification, detail):
        super().__init__(detail)
        self.classification = classification


def require(condition, detail):
    if not condition:
        raise Finding("mismatch", detail)


class Probe:
    def __init__(self, aws, raw_log, redact):
        self.aws = aws
        self.raw_log = raw_log
        self.redact = redact
        self.step = 0

    def call(self, *args, expected_error=None, endpoint=None):
        self.step += 1
        operation = " ".join(args[:2])
        started = time.monotonic()
        aws_options = {} if endpoint is None else {"endpoint": endpoint}
        try:
            process = self.aws(*args, **aws_options)
        except subprocess.TimeoutExpired as error:
            self.record(operation, started, None, error.stdout, error.stderr)
            raise Finding("blocked", f"{operation} exceeded the local subprocess deadline") from None
        self.record(operation, started, process.returncode, process.stdout, process.stderr)
        if process.returncode:
            codes = re.findall(r"\(([A-Za-z][A-Za-z0-9]*)\)", process.stderr)
            if expected_error and expected_error in codes:
                return expected_error
            stderr = self.redact(process.stderr).strip()
            if any(code in codes for code in (
                "NotImplemented", "NotImplementedException", "UnsupportedOperation",
                "UnsupportedOperationException", "UnknownOperation", "UnknownOperationException", "UnknownService",
            )) or re.search(r"\b501\b|\bnot implemented\b|\bnot supported by (the )?emulator\b", stderr, re.I):
                raise Finding("unsupported", f"{operation}: {stderr[:600]}")
            if re.search(r"could not connect|timed? out|SSL validation failed|unable to locate credentials|"
                         r"operation not permitted|unknown options|invalid choice", stderr, re.I):
                raise Finding("blocked", f"{operation}: {stderr[:600]}")
            raise Finding("mismatch", f"{operation}: {stderr[:600]}")
        if expected_error:
            raise Finding("mismatch", f"{operation} succeeded; expected {expected_error}")
        if not process.stdout.strip():
            return {}
        try:
            return json.loads(process.stdout)
        except ValueError:
            raise Finding("mismatch", f"{operation} did not return parseable JSON") from None

    def record(self, operation, started, code, stdout, stderr):
        def clean(text):
            if isinstance(text, bytes):
                text = text.decode("utf-8", errors="replace")
            clean = self.redact(text or "")
            return re.sub(r'("ReceiptHandle"\s*:\s*)"[^"]*"', r'\1"[REDACTED]"', clean)
        row = {
            "step": self.step,
            "operation": operation,
            "elapsed_seconds": round(time.monotonic() - started, 3),
            "exit_code": code,
            "stdout": clean(stdout),
            "stderr": clean(stderr),
        }
        self.raw_log.write(encoded(row) + "\n")
        self.raw_log.flush()


def s3(probe, scratch, run_id):
    bucket = f"scholarchain-bonus-s3-{run_id}"
    key = "synthetic/evidence.txt"
    body = b"ScholarChain emulator compatibility fixture\n"
    fixture = scratch / "s3-source"
    fixture.write_bytes(body)
    observed = scratch / "s3-result"
    digest = hashlib.sha256(body).hexdigest()
    checksum = base64.b64encode(hashlib.sha256(body).digest()).decode("ascii")
    probe.call("s3api", "create-bucket", "--bucket", bucket)
    put_args = ("s3api", "put-object", "--bucket", bucket, "--key", key,
                "--body", str(fixture), "--metadata", encoded({"sha256": digest}), "--if-none-match", "*",
                "--checksum-algorithm", "SHA256", "--checksum-sha256", checksum)
    probe.call(*put_args)
    probe.call(*put_args, expected_error="PreconditionFailed")
    head = probe.call("s3api", "head-object", "--bucket", bucket, "--key", key, "--checksum-mode", "ENABLED")
    downloaded = probe.call("s3api", "get-object", "--bucket", bucket, "--key", key,
                            "--checksum-mode", "ENABLED", str(observed))
    require(head.get("Metadata", {}).get("sha256") == digest, "head-object did not preserve SHA-256 metadata")
    require(head.get("ChecksumSHA256") == checksum and downloaded.get("ChecksumSHA256") == checksum,
            "head/get did not return the explicitly stored SHA-256 checksum")
    require(hashlib.sha256(observed.read_bytes()).hexdigest() == digest, "downloaded bytes changed")
    return {"duplicate_response": "PreconditionFailed", "sha256": digest, "download_bytes": len(body)}


def dynamodb(probe, _scratch, run_id):
    table = f"scholarchain-bonus-ddb-{run_id}"
    due_index = "DueIndex"
    base = ("--table-name", table)
    probe.call("dynamodb", "create-table", *base, "--billing-mode", "PAY_PER_REQUEST",
               "--attribute-definitions", encoded([
                   {"AttributeName": "pk", "AttributeType": "S"},
                   {"AttributeName": "state", "AttributeType": "S"},
                   {"AttributeName": "due", "AttributeType": "N"}]),
               "--key-schema", encoded([{"AttributeName": "pk", "KeyType": "HASH"}]),
               "--global-secondary-indexes", encoded([{
                   "IndexName": due_index,
                   "KeySchema": [{"AttributeName": "state", "KeyType": "HASH"},
                                 {"AttributeName": "due", "KeyType": "RANGE"}],
                   "Projection": {"ProjectionType": "ALL"},
               }]))
    for attempt in range(4):
        status = probe.call("dynamodb", "describe-table", *base).get("Table", {}).get("TableStatus")
        if status == "ACTIVE":
            break
        if attempt < 3:
            time.sleep(0.5)
    else:
        raise Finding("blocked", f"table did not become ACTIVE in four reads (last status {status})")
    claimed = {"pk": {"S": "job-1"}, "state": {"S": "due"}, "due": {"N": "7"}, "claim": {"S": "original"}}
    probe.call("dynamodb", "put-item", *base, "--item", encoded(claimed),
               "--condition-expression", "attribute_not_exists(pk)")
    rival = {**claimed, "claim": {"S": "rival"}}
    probe.call("dynamodb", "put-item", *base, "--item", encoded(rival),
               "--condition-expression", "attribute_not_exists(pk)", expected_error="ConditionalCheckFailedException")
    later = {"pk": {"S": "job-2"}, "state": {"S": "due"}, "due": {"N": "11"}}
    sparse = {"pk": {"S": "sparse-job"}, "state": {"S": "due"}}
    probe.call("dynamodb", "put-item", *base, "--item", encoded(later))
    probe.call("dynamodb", "put-item", *base, "--item", encoded(sparse))
    current = probe.call("dynamodb", "get-item", *base, "--consistent-read",
                         "--key", encoded({"pk": {"S": "job-1"}}))
    require(current.get("Item") == claimed, "strongly consistent read differed from winning conditional claim")
    due_keys = []
    for attempt in range(4):
        due = probe.call("dynamodb", "query", *base, "--index-name", due_index, "--scan-index-forward",
                         "--key-condition-expression", "#state = :due AND #at <= :cutoff",
                         "--expression-attribute-names", encoded({"#state": "state", "#at": "due"}),
                         "--expression-attribute-values", encoded({":due": {"S": "due"}, ":cutoff": {"N": "15"}}))
        due_keys = [item.get("pk", {}).get("S") for item in due.get("Items", [])]
        if due_keys == ["job-1", "job-2"]:
            break
        if attempt < 3:
            time.sleep(0.5)
    require(due_keys == ["job-1", "job-2"], f"due GSI ordering or sparsity differed: {due_keys}")
    return {"conditional_rejection": "ConditionalCheckFailedException", "winning_claim": "original",
            "due_keys_ascending": due_keys}


def sqs(probe, _scratch, run_id):
    queue = f"scholarchain-bonus-{run_id}"
    result = probe.call("sqs", "create-queue", "--queue-name", queue)
    queue_url = result.get("QueueUrl", "")
    uri = urlsplit(queue_url)
    # Never feed a generated non-loopback URL back to the CLI, even though the
    # forced AWS endpoint and process sandbox would also prevent network escape.
    expected_path = f"/000000000000/{queue}"
    if (uri.scheme not in {"http", "https"} or uri.hostname not in {"127.0.0.1", "localhost", "0.0.0.0"}
        or uri.port != 9297 or uri.path != expected_path or uri.username or uri.password
        or uri.query or uri.fragment):
        raise Finding("blocked", f"create-queue returned an untrusted URL: {queue_url}")
    # Rebase only the emulator's verified local alias and exact account/resource.
    # The AWS CLI never receives an HTTP QueueUrl or untrusted destination.
    request_url = f"https://127.0.0.1:9297{expected_path}"
    address = ("--queue-url", request_url)
    body = "synthetic queue payload"
    sent = probe.call("sqs", "send-message", *address, "--message-body", body)
    received = probe.call("sqs", "receive-message", *address, "--wait-time-seconds", "1",
                          "--max-number-of-messages", "1", "--visibility-timeout", "2")
    messages = received.get("Messages", [])
    require(len(messages) == 1, f"expected one received message, got {len(messages)}")
    message = messages[0]
    digest = hashlib.md5(body.encode("utf-8"), usedforsecurity=False).hexdigest()
    require(message.get("Body") == body and message.get("MessageId") == sent.get("MessageId")
            and sent.get("MD5OfMessageBody") == digest,
            "sent and received message data or service checksum did not match")
    receipt = message.get("ReceiptHandle")
    require(isinstance(receipt, str) and receipt, "receive-message returned no receipt handle")
    probe.call("sqs", "delete-message", *address, "--receipt-handle", receipt)
    time.sleep(2.05)  # Observe after visibility timeout, so in-flight invisibility cannot fake a pass.
    empty = probe.call("sqs", "receive-message", *address, "--wait-time-seconds", "1", "--max-number-of-messages", "1")
    require(not empty.get("Messages"), "deleted message reappeared after its visibility timeout")
    return {"round_trip_body": body, "after_delete_count": len(empty.get("Messages", [])),
            "visibility_timeout_seconds": 2, "queue_url_rebased_to_https_loopback": request_url != queue_url}


def s3_vectors(probe, _scratch, run_id):
    bucket = f"scholarchain-bonus-vector-{run_id}"
    index = "synthetic-index"
    probe.call("s3vectors", "create-vector-bucket", "--vector-bucket-name", bucket)
    address = ("--vector-bucket-name", bucket, "--index-name", index)
    probe.call("s3vectors", "create-index", *address, "--data-type", "float32", "--dimension", "3",
               "--distance-metric", "cosine")
    inputs = [
        {"key": "keep", "data": {"float32": [0.9, 0.1, 0.0]}, "metadata": {"cohort": "included"}},
        {"key": "exclude", "data": {"float32": [1.0, 0.0, 0.0]}, "metadata": {"cohort": "excluded"}},
    ]
    probe.call("s3vectors", "put-vectors", *address, "--vectors", encoded(inputs))
    response = probe.call("s3vectors", "query-vectors", *address, "--top-k", "2",
                          "--query-vector", encoded({"float32": [1.0, 0.0, 0.0]}),
                          "--filter", encoded({"cohort": {"$eq": "included"}}),
                          "--return-metadata", "--return-distance")
    rows = response.get("vectors", [])
    require([row.get("key") for row in rows] == ["keep"], "filtered results did not exclude the closest disallowed row")
    require(rows[0].get("metadata", {}).get("cohort") == "included", "expected metadata was not returned")
    distance = rows[0].get("distance")
    expected_distance = 1.0 - 0.9 / (0.9**2 + 0.1**2)**0.5
    require(isinstance(distance, (int, float)) and abs(distance - expected_distance) < 1e-4,
            f"cosine distance differed: expected approximately {expected_distance}, observed {distance}")
    return {"returned_keys": ["keep"], "distance": distance, "fixture_dimensions": 3}


def neptune_control(probe, _scratch, run_id):
    cluster_id = f"sc-bonus-{run_id}"
    instance_id = f"{cluster_id}-writer"
    probe.call("neptune", "create-db-cluster", "--db-cluster-identifier", cluster_id,
               "--engine", "neptune", "--enable-iam-database-authentication")
    probe.call("neptune", "create-db-instance", "--db-cluster-identifier", cluster_id,
               "--db-instance-identifier", instance_id, "--engine", "neptune",
               "--db-instance-class", "db.r5.large")
    result = probe.call("neptune", "describe-db-clusters", "--db-cluster-identifier", cluster_id)
    clusters = result.get("DBClusters", [])
    require(len(clusters) == 1 and clusters[0].get("DBClusterIdentifier") == cluster_id,
            "describe-db-clusters did not return the created cluster")
    instance = probe.call("neptune", "describe-db-instances", "--db-instance-identifier", instance_id)
    instances = instance.get("DBInstances", [])
    require(len(instances) == 1 and instances[0].get("DBInstanceIdentifier") == instance_id,
            "describe-db-instances did not return the created writer")
    endpoint = clusters[0].get("Endpoint") or instances[0].get("Endpoint", {}).get("Address")
    port = clusters[0].get("Port") or instances[0].get("Endpoint", {}).get("Port")
    usable = endpoint in {"127.0.0.1", "0.0.0.0", "localhost"} and port in range(9297, 9302)
    return {"cluster": cluster_id, "status": clusters[0].get("Status"), "address": endpoint, "port": port,
            "published_data_endpoint": f"https://127.0.0.1:{port}" if usable else None}


def neptune_data(probe, _scratch, run_id, target):
    fixture = f"researcher-{run_id}"
    endpoint = target.get("published_data_endpoint")
    common = {"endpoint": endpoint} if endpoint else {}
    params = ("--parameters", encoded({"fixture": fixture}))
    probe.call("neptunedata", "execute-open-cypher-query", "--open-cypher-query",
               "CREATE (p:BonusProbe {id: $fixture}) RETURN p.id AS id", *params, **common)
    read = probe.call("neptunedata", "execute-open-cypher-query", "--open-cypher-query",
                      "MATCH (p:BonusProbe {id: $fixture}) RETURN p.id AS id LIMIT 1", *params, **common)
    require(read.get("results") == [{"id": fixture}], "parameterized graph creation did not round-trip")
    return {"rows": read["results"], "route": endpoint or "primary service endpoint (no validated cluster endpoint)"}


def bedrock(probe, scratch, _run_id):
    output = scratch / "modeled-bedrock-output"
    reply = probe.call("bedrock-runtime", "invoke-model", "--model-id", "amazon.titan-embed-text-v2:0",
                       "--content-type", "application/json", "--accept", "application/json",
                       "--cli-binary-format", "raw-in-base64-out", "--body",
                       encoded({"inputText": "synthetic emulator fixture", "dimensions": 256}), str(output))
    if not output.is_file():
        raise Finding("mismatch", "invoke-model returned success without an output file")
    try:
        body = json.loads(output.read_text(encoding="utf-8"))
    except ValueError:
        raise Finding("mismatch", "modeled payload was not JSON") from None
    probe.record("bedrock-runtime modeled body", time.monotonic(), 0, encoded(body), "")
    vector = body.get("embedding", [])
    require(reply.get("contentType") == "application/json" and len(vector) == 256
            and all(type(value) in (int, float) for value in vector),
            "modeled response did not have the expected content type and 256 numeric values")
    return {"modeled_dimensions": len(vector), "content_type": reply.get("contentType"),
            "model_inference_verified": False}


MATRIX = (
    ("S3", "Conditional put succeeds once; replay is rejected; read has original bytes and SHA-256", s3),
    ("DynamoDB", "CAS rejects rival; strong read retains original; sparse due GSI returns two jobs in due order", dynamodb),
    ("SQS", "Send, receive the same message, delete, then no delivery after visibility expires", sqs),
    ("S3 Vectors", "Two synthetic vectors queried by metadata; only allowed vector with expected cosine distance returns", s3_vectors),
    ("Neptune control", "Created fixture cluster and writer are both describable", neptune_control),
    ("Neptune data", "Parameterized openCypher creates and retrieves a synthetic node using a verified loopback route", neptune_data),
    ("Bedrock runtime", "Emulator returns modeled JSON matching requested Titan vector shape", bedrock),
)


def run_matrix(aws, evidence, scratch, run_id, redact):
    summary = []
    neptune_target = {}
    for name, expected, action in MATRIX:
        slug = name.lower().replace(" ", "-")
        started = time.monotonic()
        with (evidence / f"{slug}.jsonl").open("x", encoding="utf-8") as raw:
            probe = Probe(aws, raw, redact)
            try:
                extra = (neptune_target,) if action == neptune_data else ()
                observed = action(probe, scratch, run_id, *extra)
                if action == neptune_control:
                    neptune_target = observed
                status = "pass"
            except Finding as finding:
                status, observed = finding.classification, str(finding)
            except (OSError, RuntimeError, TypeError, ValueError, AttributeError) as error:
                status, observed = "blocked", redact(f"{type(error).__name__}: {error}")
        summary.append({"service": name, "expected": expected, "observed": observed,
                        "classification": status, "elapsed_seconds": round(time.monotonic() - started, 3),
                        "raw_artifact": f"{slug}.jsonl"})
        print(f"{name}: {status}", flush=True)
    with (evidence / "matrix.json").open("x", encoding="utf-8") as artifact:
        json.dump(summary, artifact, indent=2)
        artifact.write("\n")
    # Unsupported/mismatch are experiment observations; successful execution of
    # the matrix means every planned service was attempted and recorded.
    return 0
