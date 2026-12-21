# Incident Lens

## Run the microservice lab

With Java 21, run these commands from the project root in PowerShell. Stop any previous dashboard on port 8080 before rebuilding.

```powershell
.\mvnw.cmd package
java -jar target/incident-lens-1.0.0.jar --spring.profiles.active=lab --spring.web.resources.static-locations=classpath:/static/,file:./target/scenario/
```

Open [the service lab](http://127.0.0.1:8080/lab.html) and select **Run all scenarios**. Each button repeats a real local HTTP checkout. A second checkout checks recovery. The dashboard shows the last trace and keeps each button's latest checkout status until reload. See [scenario details](docs/scenarios.md).

## Reproduce connection exhaustion locally

Run `./mvnw.cmd -Dtest=PoolExhaustionTest package` from PowerShell. Start the built JAR from the same folder with
`java -jar target/incident-lens-1.0.0.jar --spring.web.resources.static-locations=classpath:/static/,file:./target/scenario/`.
Open [the pool report](http://127.0.0.1:8080/pool.html). The report displays the last successful test saved in target/scenario/pool.json. Only keep report files in this served folder.

Six JDBC workers compete for two HikariCP connections to an in-memory H2 database. After a baseline, the test holds both connections until six workers queue, then returns one after 500 ms. It repeats with both held beyond the 2 s acquisition timeout and checks that the RCA classifier recognizes each exception as POOL. Finally it returns both connections and verifies six successful queries. This measures local JDBC worker latency, independent of HTTP, Splunk and AI.

Java 21 and Spring Boot 3.5 service for on-demand Splunk incident triage. The dashboard shows a suspected application, failure signature, event counts, sample timestamps and a suggested verification step.

## Run locally

With JDK 21 in PowerShell, run the packaged application if already built.

```powershell
java -jar target/incident-lens-1.0.0.jar
```

To build from source, run these commands in the repository root. The included Maven wrapper downloads Maven and dependencies on first use. On Linux or macOS use `sh mvnw`.

```powershell
.\mvnw.cmd test
.\mvnw.cmd package
java -jar target/incident-lens-1.0.0.jar
```

Open [the dashboard](http://127.0.0.1:8080/). Each page load runs an analysis. The default demo uses fixed synthetic events in every window. Try trace `demo-1` to see orders pool exhaustion alongside a checkout timeout. Any other trace gives an empty result.

## Connect Splunk

Use a read-only search account with access to the target index. Supply a Splunk bearer token through your secret manager as RCA_TOKEN. Set these variables in the shell before starting the JAR.

```powershell
$env:RCA_DEMO="false"
$env:RCA_SPLUNKURL="https://splunk.example.com:8089"
$env:RCA_INDEX="production"
```

Use the management base URL without a trailing slash. The JVM must trust its TLS certificate. The search uses the v2 jobs export endpoint and expects newline-separated JSON result objects. Check the field mapping in [Splunk.java](src/main/java/io/rca/Splunk.java) against your events before relying on results.

## Enable AI ranking

Set RCA_KEY through your secret manager. Enable only for an approved provider. The following examples show the default endpoint and model. Override them for another compatible Chat Completions service supporting JSON object responses.

```powershell
$env:RCA_AI="true"
$env:RCA_AIURL="https://api.openai.com/v1/chat/completions"
$env:RCA_MODEL="gpt-4.1-mini"
```

Restart after configuration changes. AI can also run on demo data. The agent shares numeric application aliases, candidate IDs, signal categories, counts and whether the search was trace-filtered. Raw text, timestamps, trace values and application names stay out of the model request. Provider usage may incur charges.

## API

```powershell
Invoke-RestMethod 'http://127.0.0.1:8080/api/analysis?minutes=30&trace=demo-1' | ConvertTo-Json -Depth 6
```

GET /api/analysis accepts minutes from 1 to 1440 (default 30) and an optional trace of up to 100 ASCII letters, digits, underscores or hyphens. An empty trace searches across traces. Trace values appear in request URLs.

A 200 response includes demo, mode, eventCount, limitReached, suspect, nextCheck and evidence. A null suspect means the search was inconclusive. Invalid inputs return 400. Search or parsing failures return 502. Check the token, TLS trust, endpoint, index access and export messages. AI failures fall back to rules.

The application binds to loopback and has no user authentication. Keep it local unless you add access controls, rate limits and TLS. See [analysis design and test scenarios](docs/scenarios.md).
