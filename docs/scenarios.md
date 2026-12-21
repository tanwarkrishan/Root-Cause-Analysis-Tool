# Analysis design and scenarios

## Local checkout lab

The Spring lab profile hosts four lightweight HTTP services in one JVM on separate ephemeral loopback ports. These are test doubles for a checkout system. They use no real credentials, inventory or payment gateway. The coordinator calls User Login and then Order. Order probes H2, checks Inventory and calls Payment only if inventory succeeds. Each request carries the checkout UUID. Service events feed the same RCA rules locally without sending anything to Splunk or AI.

| POST suffix | Injected condition | Observed checkout status |
| --- | --- | --- |
| HEALTHY | All four respond | 200 |
| POOL | Two held Hikari connections block Order for 750 ms | 503 |
| PAYMENT | Payment returns 402 after inventory succeeds | 502 |
| INVENTORY_DOWN | Inventory listener stops, Order sees refusal and skips payment | 502 |
| ORDER_DOWN | Order listener stops after setup, no inventory or payment calls | 503 |
| LOGIN_FAIL | Login rejects the synthetic request | 401 |
| LOGIN_TIMEOUT | Login sleeps 900 ms against a 400 ms client deadline | 504 |

Example PowerShell call

```powershell
Invoke-RestMethod -Method Post -Uri http://127.0.0.1:8080/api/lab/INVENTORY_DOWN -ContentType application/json -Body '{}' | ConvertTo-Json -Depth 8
```

The API returns HTTP 200 for a completed experiment. Inspect checkoutStatus for the simulated customer outcome, steps for completion order, analysis for attribution and recovered for a fresh healthy checkout. Concurrent experiments receive HTTP 409. A stopped listener is restarted before recovery. The lab has no authentication and should remain local. The separate six-worker pool report uses a two-second deadline.

## How to read the evidence

1. Splunk searches one configured index for ERROR, FATAL, Exception or timeout with an optional trace_id filter. It returns at most 500 matches. A full sample can omit earlier failures.
2. The first populated field among service_name, service, application and app identifies the logging application. Missing attribution appears as unknown. Each event contributes once, using the first matching signature in the first 2,000 characters of _raw.
3. Rules prioritize memory, connection pool exhaustion, DNS, refused connections, authentication, null pointer and timeout in that order. Within each category, larger groups come first. Unmatched events appear as OTHER and cannot win. Sample time is the first returned event in the group.
4. The optional agent can rerank the first 30 recognized groups or abstain. It can only select an existing ID. An invalid selection or provider error produces rules-ai-unavailable. No eligible candidates means no model call.
5. Verify the hypothesis against trace order, dependency metrics and recent deployments. The emitting service may be a caller of the failing dependency. Unrelated incidents can share a window. The analyzer does not reconstruct a dependency graph or perform remediation.

## Automated coverage

[IncidentTest](../src/test/java/io/rca/IncidentTest.java) runs without network credentials. The Spring MVC tests exercise the HTTP layer. The integration fixtures replace outbound HTTP transport.

| Scenario | Expected result |
| --- | --- |
| Two orders pool failures and one checkout timeout | Orders selected with count 2 |
| Absent demo trace | Zero events |
| Oversized window or SPL characters | HTTP 400 |
| DNS, refused connection, memory, authentication, null pointer, unmatched | Correct category per parameterized case |
| Valid model ID and abstention | Rerank, then return no suspect |
| Sensitive fixture | No raw secret, trace value or application name in model request |
| Invented model ID | Rule fallback |
| Splunk error message | HTTP 502 without upstream detail |

## Live acceptance checklist

Use a nonproduction index with a known trace. Compare the time window and trace filter in Splunk with the returned counts and sample times. Confirm demo is false. Check application attribution and adjust field names if needed. Enable AI and verify mode is ai for a recognized signal. Test a rejected model credential in a separate test configuration and confirm rules-ai-unavailable. Restore valid credentials before operational use.
