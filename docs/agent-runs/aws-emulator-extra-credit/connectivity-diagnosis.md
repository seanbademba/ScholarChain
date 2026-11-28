# Targeted emulator connectivity diagnosis

The human authorized one bounded diagnostic and repair round and one independently reviewed rerun. The diagnosis used the existing AWS Emulator 1.0.665 Linux ARM64 image, Docker Engine 29.9.3 and synthetic local probes. It made no STS or AWS service calls.

| Observation | Successful setup smoke | Blocked experiment and targeted reproduction |
| --- | --- | --- |
| Docker network | Docker's default bridge | Dedicated internal-only bridge |
| Host port 9297 | Explicit loopback publication, verified by successful TLS health and STS | Explicit loopback publication requested, but effective port map was `{"9297/tcp":[]}` and `docker port` returned no mapping |
| Container readiness | Earlier CA-verified health returned `200` | Emulator advertised readiness and disabled telemetry. In-container TCP 9297 was in `LISTEN` state and accepted a loopback connection |
| Host reachability | Loopback TLS worked | Host loopback TCP returned errno 61 and TLS curl returned error 7 |
| Container egress | Setup image smoke configuration | Diagnostic internal bridge had zero default routes |

**Root cause:** Docker recorded the requested port binding but did not publish it on the internal-only network. The ready listener and successful in-container connection ruled out startup, listener binding and insufficient wait time as the cause of the host refusal. Docker's maintainer explains that Docker publishes ports through a container's default-gateway network, which an internal-only container lacks. [Moby explanation](https://github.com/moby/moby/discussions/53256)

The diagnostic removed its container, generated credentials and private network. The repair must preserve offline egress isolation and use a verified loopback path. The earlier successful setup is comparison evidence only.
