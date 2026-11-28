# DynamoDB DescribeTable latency diagnostic

The failed application run's first DescribeTable request stopped at a two-second per-call cap. This independent service probe measured how long the pinned local emulator took to describe a just-created DynamoDB table with a sparse due index. The diagnostic established its own verified signed loopback STS identity before starting any fixture operations. It used the existing network-none Docker instance and TLS byte relay, and did not run the application suite or full service matrix.

```bash
/opt/homebrew/bin/python3 -B experiments/aws-emulator/run.py --env emulator --mode dynamodb-diagnostic
```

The exact working-copy sources used for run `3189df81f55a` are identified by hash. The Git baseline was `85de40ceb3b10d9cc283f52123a9b06c1f395466`, with the diagnostic mode in a working-copy draft. [Source hashes](diagnostic-source.sha256)

| Arm | First DescribeTable | Second DescribeTable |
| --- | ---: | ---: |
| Separate AWS CLI invocations | 3,028 ms | 300 ms |
| Fresh Python HTTPS connections | 3,007 ms | 125 ms |
| One reused Python HTTPS connection after six creates | 2,960 ms | 5 ms |

Each indexed CreateTable returned `CREATING` for the table and GSI. Every DescribeTable returned table and GSI `ACTIVE`. The Python arms verified TLS 1.3 and the repeated-connection arm confirmed the socket was reused. CLI timing includes subprocess overhead. This demonstrates the cold-path delay exists with fresh and reused connections under the same isolated relay. It does not determine emulator internals or establish a latency guarantee.

The two-second cap was shorter than all three observed cold paths and the earlier matrix's 3.022-second indexed DescribeTable. A test-only increase to the per-call readiness cap can accommodate this measured delay within the unchanged aggregate readiness deadline. The diagnostic did not test that fixture change. No production timeout or relay change was required for this comparison. All cleanup checks passed. [CLI raw results](dynamodb-cli-diagnostic.jsonl) [Python raw results](dynamodb-python-diagnostic.jsonl) [Cleanup](cleanup.json)

After capture, the wire helper added input checks for the launcher's verified STS ARN and pinned emulated credential formats. The CLI and wire requests, TLS parameters, and timing bounds were unchanged. The isolated launcher had already verified the same identity and credential formats during the recorded run.
