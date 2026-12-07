# ebean-insight-cli

A command line tool for the `ebean-insight` `/v1` API — list applications and
environments, browse captured DB query plans, and request fresh plan captures.

It is built with [picocli](https://picocli.info) and is designed to compile to a
**single GraalVM native-image binary** (`insight`) so it can be installed and run
without a JVM.

## How it connects

The CLI reaches the server one of three ways, resolved in this order:

1. **Static URL** — pass `--url http://host:port` (e.g. an ingress or a
   port-forward you manage yourself). When set, everything below is ignored.
2. **A running `insight forward` daemon** — if one is active for the same target
   (namespace/service/port), short commands automatically reuse its tunnel
   (fast, no per-command startup). See [Daemon mode](#daemon-mode). Use
   `--no-shared` to bypass it.
3. **Per-command port-forward (fallback)** — otherwise the CLI starts and
   supervises its own `kubectl port-forward` (via `ebean-insight-forwarder`) for
   the duration of the command, reusing **your existing cluster access**
   (EKS/`kubectl` credentials + RBAC) as authentication, then tears it down on
   exit. No API keys or OAuth required.

Connection options (shared by every subcommand):

| Option | Default | Meaning |
|--------|---------|---------|
| `--url` | – | Static base URL. When set, the port-forward options below are ignored. |
| `--namespace` | *required* | Kubernetes namespace. No built-in default — set per call or persist it (see [Configuration](#configuration)). |
| `--service` | *required* | Service to port-forward to. No built-in default — set per call or persist it. |
| `--target-port` | `8091` | Service port. |
| `--local-port` | `0` | Local port to bind; `0` picks a free ephemeral port. |
| `--context` | – | `kubectl` context to use. |
| `--ready-timeout` | `20` | Seconds to wait for the forward to become ready. |
| `--no-shared` | `false` | Ignore any running `insight forward` daemon; start a private forward. |

`--namespace` and `--service` are deployment-specific and have **no built-in
defaults** — supply them on the command line, or persist them once with
`insight config` (below). A port-forward command fails fast with a clear message
if neither a flag, config value, nor `--url` provides a target.

## Configuration

Persist any connection option in `~/.insight/config.properties` so you don't have
to pass it every time. Explicit flags always override the stored value, which in
turn overrides the built-in default. Manage it with `insight config`:

```bash
insight config set url https://insight.example.com
insight config set auth-client-id <id>
insight config list
insight config get url
insight config unset url
insight config path                 # prints the file location
```

Persistable keys: `url`, `namespace`, `service`, `target-port`, `local-port`,
`context`, `ready-timeout`, `output`, `auth-domain`,
`auth-user-pool-id`, `auth-client-id`, `auth-scope`, `auth-redirect-port`.

Resolution precedence for every option: **explicit flag → active profile → base config →
built-in default** (the built-in default only exists for non-identifying values
such as `target-port`). For example, set JSON as your default output format:

```bash
insight config set output json     # every command now defaults to -o json
insight envs                       # JSON
insight envs -o text               # flag still overrides to plain text
```

## Profiles

When you need to switch between targets (e.g. prod vs test, or APAC vs NA),
use named profiles. Each profile is a `.properties` file in
`~/.insight/profiles/` and an associated token file `~/.insight/token-<name>.json`.
The active profile's settings are merged over the base config at runtime.

The easiest way to create a profile is with `insight setup`:

```bash
# Bootstrap each profile in one command (fetches auth config from the server)
insight setup https://insight-apac-prod.example.com --profile apac-prod
insight setup https://insight-apac-test.example.com --profile apac-test

# List and switch profiles
insight config profiles          # list all profiles (* = active)
insight config use apac-prod     # activate a profile
insight config which             # show the active profile
insight config use --none        # go back to base config

# One-off override without switching the active profile
insight envs --profile apac-test
```

Or set profile keys manually:

```bash
insight config set --profile apac-prod url            https://insight-apac.example.com
insight config set --profile apac-prod auth-client-id <prod-client-id>
insight config set --profile apac-prod auth-domain    https://prod.auth.ap-southeast-2.amazoncognito.com
insight config set --profile apac-prod auth-scope     openid
insight login --profile apac-prod
```

Global preferences (like `output=json`) live in the base config and apply to
all profiles — set them without `--profile`:

```bash
insight config set output json
```

## Authentication

Two independent mechanisms, depending on how the server is configured and how
you reach it:

- **Port-forward (default)** — auth *is* your Kubernetes access: the tunnel only
  works because your `kubectl`/EKS credentials and RBAC let you forward to the
  Service. No token is required.
- **OAuth2 bearer token (`insight login`)** — when the server has JWT
  enforcement enabled (`insight.auth.enabled=true`, see
  [docs/auth.md](../docs/auth.md)), authenticate once via the Cognito Hosted UI
  and the CLI sends `Authorization: Bearer <token>` on every request. This works
  over **both** port-forward and `--url`.

> The server can also accept a long-lived shared-secret API key as
> `Authorization: Bearer <key>` on `/v1` (config `insight.api.key`). That path
> is intended for non-interactive clients such as the MCP server; the CLI does
> not provide a flag for it — interactive users authenticate via `insight login`.

### OAuth2 login

The easiest way to configure OAuth2 is `insight setup`, which fetches the auth
settings from the server automatically:

```bash
insight setup https://<insight-host>   # sets url, auth config, and runs login
```

Or configure manually — point the CLI at your OIDC provider's **public** app
client (PKCE; no client secret). Each port in `auth-redirect-ports` must match a
callback URL registered on the app client (`http://127.0.0.1:<port>/callback`):

```bash
insight config set auth-domain    https://<your>.auth.<region>.amazoncognito.com
# or derive the domain from the user pool id instead:
#   insight config set auth-user-pool-id <region>_<poolId>
insight config set auth-client-id  <public-app-client-id>
insight config set auth-scope      openid                       # default: openid
insight config set auth-redirect-ports 9876,9877,9878           # optional (these are the defaults)
```

Then:

```bash
insight login           # opens the browser; completes via a loopback redirect
insight login --device  # device code flow (RFC 8628) — no browser/port needed
insight whoami          # show the cached identity + token expiry
insight logout          # remove the cached token (~/.insight/token.json)
```

`insight login` runs the OAuth2 Authorization-Code + PKCE flow: it tries each
port in `auth-redirect-ports` in order (binding the first available), opens your
browser to the Hosted UI, captures the redirected authorization code, exchanges
it for tokens, and caches them in `~/.insight/token.json` (owner-only `0600`).
Subsequent commands load that token and **silently refresh** it (via the refresh
token) when it has expired. When the token cannot be refreshed, the server
returns `401` and you simply re-run `insight login`.

`insight login --device` uses the Device Authorization Grant (RFC 8628): no local
port is needed — the CLI prints a short code for you to enter at the auth
server's activation URL. Useful in headless or SSH environments.

#### Security properties

The PKCE login flow implements all three security requirements from
[RFC 8252](https://datatracker.ietf.org/doc/html/rfc8252) (OAuth 2.0 for Native Apps):

| Property | Implementation |
|----------|---------------|
| **PKCE** (S256) | A cryptographically random verifier is generated per login; the SHA-256 challenge is sent with the auth request and the verifier is sent only at token exchange — protects against auth-code interception. |
| **State parameter** | A 128-bit random state token is generated, included in the auth URL, and verified against the callback — protects against CSRF. |
| **Loopback-only binding** | The callback server binds to `127.0.0.1`, not `0.0.0.0` — the redirect cannot be intercepted by another host on the network. |

| Config key | Default | Meaning |
|------------|---------|---------|
| `auth-domain` | – | Hosted-UI domain (e.g. `https://app.auth.ap-southeast-2.amazoncognito.com`). |
| `auth-user-pool-id` | – | Alternative to `auth-domain`: derive the domain from the user pool id. `auth-domain` wins if both are set. |
| `auth-client-id` | – | Public app client id (PKCE, no secret). |
| `auth-scope` | `openid` | Requested OAuth2 scope(s). |
| `auth-redirect-ports` | `9876,9877,9878` | Comma-separated loopback callback ports tried in order. Each must match a registered callback URL `http://127.0.0.1:<port>/callback`. Set to `0` for a random OS-assigned port (requires an RFC 8252-compliant auth server such as Entra ID). |

## Daemon mode

Each short command otherwise pays the ~1–3s cost of establishing (and then
tearing down) a `kubectl port-forward`. Running a **daemon** keeps one supervised
tunnel open so every command becomes fast and stateless:

```bash
insight forward            # holds the tunnel open; Ctrl-C to stop
# ... in another shell, these reuse it automatically (no per-command startup):
insight envs
insight plans -n 5
```

`insight forward` (alias `daemon`):

- starts a supervised `kubectl port-forward` and **keeps it alive** across pod
  rolls / connection drops (this is where the forwarder's reconnect logic earns
  its keep);
- advertises its stable local URL in `~/.insight/forward.properties` so other
  commands discover and reuse it (skip with `--no-register`);
- cleans up that advert and reaps the `kubectl` child on Ctrl-C / SIGTERM.

Discovery is target-scoped and self-healing: an advert is only reused when the
namespace/service/port match and the daemon is both alive (pid check) and
reachable (TCP probe); a stale advert is ignored and removed, falling back to a
per-command forward.

## Commands

| Command | Description |
|---------|-------------|
| `insight forward` (alias `daemon`) | Hold a supervised port-forward open for other commands to reuse. `--no-register` to not advertise it. |
| `insight apps [--active-within-minutes N \| --active-within-hours N]` | List known applications. |
| `insight envs` | List known environments. |
| `insight metrics --app X [--name] [--label] [--kind] [--type] [--plan-capable]` | List an app's metrics (ID, NAME, HASH, LOC); full SQL with `-o json`. |
| `insight metric [<app>] [<hash>] [--app] [--hash] [--env] [-i]` | Show one metric (name, location, full SQL) by its hash. `-i` drives an interactive drill-down (sql/plan/capture/trend/history) for the hash. |
| `insight top [--app] [--env] [--by <dim>] [--sort total\|mean\|max\|count\|value] [--name] [--kind] [--type] [--since-minutes N \| --since-hours N] [--plan-capable] [-n N] [--chart] [-i]` | Rank metrics over a window, grouped by `--by` (dimension, default `label`; also `name`, `hash`, `type`, `kind`, any tag) and ranked by `--sort`. Omit `--app` to span all apps. `--chart` renders a horizontal Pareto bar chart; `-i` drives an interactive drill-down. |
| `insight trend [<app>] [<hash>] [--app] [--hash] [--env] [--by total\|mean\|max\|count] [--since-minutes N \| --since-hours N]` | Per-bucket trend column charts for one metric (tall top chart = `--by` measure, lower chart = calls). |
| `insight missing-plans [--app] [--env] [--by total\|mean\|max\|count] [--since-minutes N \| --since-hours N] [--older-than-minutes N \| --older-than-hours N] [--capture [--yes]] [-n N] [-i]` | Plan-capable metrics with no recent plan, ranked by cost. `--env` scopes the cost ranking to one environment (and targets it with `--capture`). `--capture` requests a plan for every listed row (capped by `-n`); `-i` drives an interactive drill-down. |
| `insight plans [--app] [--env] [--label] [--hash] [--since-minutes N] [--since-hours N] [-n/--limit N]` | List recently captured query plans (tabular). |
| `insight pending [--app] [--env] [--hash] [--label]` | List in-flight plan captures — requested but not yet collected (durable; shows AGE, ages out after ~15 min). |
| `insight plan <planId> [--raw]` | Show one captured plan. `--raw` prints only the EXPLAIN plan text. |
| `insight changes [--app] [--env] [--hash] [--change-type FIRST\|CHANGED] [--label] [--kind] [--type] [--since-minutes N \| --since-hours N] [-n/--limit N] [-i]` | List recent plan-shape change events (newest first). `--change-type` selects FIRST/CHANGED; `--label`/`--kind`/`--type` filter by the metric's tags. `-i` drives an interactive drill-down: pick a change to diff, then drill into the query (sql/plan/capture/trend). |
| `insight change <id> [--raw]` | Show one plan-change event: from/to plans and a unified EXPLAIN diff. `--raw` prints only the to-plan EXPLAIN text. |
| `insight capture [<app>] [<hash>...] [--app] [--hash] [--stdin] [--env]` | Request a fresh plan capture for one or more metric hashes (space or comma separated). `--app`/`--hash` are flag-form alternatives to the positionals; `--stdin` reads additional whitespace/comma/newline-separated hashes from standard input. |
| `insight describe [QUERY...]` | Search documented API operations and show matching response schemas; without a query, list all operations. |
| `insight setup <url> [--profile NAME] [--no-login]` | Bootstrap the CLI from a server URL: sets url, fetches auth config, and logs in. |
| `insight config <set\|get\|unset\|list\|path\|use\|profiles\|which>` | Manage persisted settings. `use <name>` activates a profile; `use --none` deactivates; `profiles` lists available; `which` shows the active one. |
| `insight reference [COMMAND]` | Print the complete command and option reference; pass a top-level command such as `config` to filter it. |
| `insight login [--timeout-seconds N] [--profile NAME]` | Authenticate via Cognito (OAuth2 + PKCE) and cache the bearer token. |
| `insight whoami [--profile NAME]` | Show the cached login identity and token expiry. |
| `insight logout [--profile NAME]` | Remove the cached bearer token. |

Every command supports `-h`/`--help`, and the root supports `-V`/`--version`.
Run `insight reference` for the generated reference, or `insight reference config`
to show only one top-level command and its subcommands.

The server exposes its OpenAPI document at `/api/openapi.yaml` and
`/api/openapi.json`. `insight describe` fetches the JSON document using the
configured URL or port-forward and any cached bearer token.

## Output format

The data commands (`apps`, `envs`, `top`, `metric`, `metrics`, `trend`,
`missing-plans`, `plans`, `plan`, `pending`, `capture`) accept `-o`/`--output`
with `text` (default) or `json`:

```bash
insight envs -o json
insight plans -n 5 --output json | jq '.[].label'
```

JSON is emitted compact (one line, pipe to `jq` to pretty-print) and an empty
result is rendered as `[]`. For `plan`, `-o json` takes precedence over `--raw`.
Set `insight config set output json` to make JSON the default for every command.

### Colour

Chart glyphs (the `top --chart` / interactive bars and the `trend` column charts)
are tinted to stand out from labels and numbers. Colour is only emitted to an
interactive terminal — piped output, redirected files and `-o json` stay plain.
Set `NO_COLOR=1` to disable, or `INSIGHT_COLOR=always` to force colour on (e.g.
when piping into a pager that interprets ANSI).

## Common use cases

### 0. One-time setup — persist your target

**Static URL + OAuth2 (recommended):**

```bash
# One command bootstraps everything (fetches auth config from the server)
insight setup https://<insight-host>

# Or configure manually:
insight config set url            https://<insight-host>
insight config set auth-client-id <public-app-client-id>
insight config set auth-domain    https://<pool>.auth.<region>.amazoncognito.com
insight config set auth-scope     openid
insight login                     # opens browser; caches a bearer token

insight config set output json    # optional: default to JSON
insight envs                      # smoke test
```

**Multiple targets with profiles (e.g. APAC prod + test):**

```bash
insight setup https://insight-apac-prod.example.com --profile apac-prod
insight setup https://insight-apac-test.example.com --profile apac-test
insight config use apac-prod           # activate prod
insight envs --profile apac-test       # one-off against test without switching
```

**Kubernetes port-forward (cluster-internal servers):**

```bash
insight config set namespace ebean-insight
insight config set service   ebean-insight
insight config set context   <kube-context>            # optional
insight config set output    json                      # optional
insight envs                                           # smoke test
```

With any of these persisted, every command below "just works" without connection flags.

### 1. See what's reporting

```bash
insight apps                       # applications sending metrics
insight envs                       # environments (e.g. dev, test)
```

### 2. Find the most expensive queries

```bash
insight top                                  # all apps, by total time, last 60 min
insight top --sort mean --since-hours 6      # rank by mean over a wider window
insight top --sort max                       # worst single execution
insight top --sort count                     # highest call volume
insight top --by name                        # coarsest level: roll up per metric family
insight top --by label                       # middle level: one row per label tag (the default)
insight top --app myapp --by hash            # finest level: individual queries
insight top --app myapp --env test           # scope to one app / one env
insight top --plan-capable                   # only queries that can have a plan captured
insight top --chart                          # horizontal Pareto bar chart (cum% for total/count)
insight top --sort mean -i                   # interactive drill-down (sql/plan/capture/trend/history)
```

`--by` selects which of the three aggregation levels to rank: `name` (coarsest —
metric families), `label` (the default middle level — one row per label tag), and
`hash` (finest — individual queries, whose `HASH` feeds `capture`/`plans`). It can
also group by any other tag key such as `type` or `kind`.

The `--chart` view renders dependency-free Unicode bars scaled to the largest
row; for additive measures (`total`, `count`) it also annotates a running
cumulative percentage so you can see the Pareto "vital few". `-i` prints a
numbered, bar-annotated list and then waits for you to pick a row and an action
(**s**ql / **p**lan / **c**apture / **t**rend / **h**istory) — a guided
drill-down without a full-screen TUI. It reads line-by-line from stdin, so a
session can be scripted via a pipe. With `-o json` or on a non-interactive
stream it falls back to plain output.

### 2b. Drill into one metric

```bash
insight metric myapp <hash>                  # name, location and full SQL for one hash
insight metric myapp <hash> -i               # interactive drill-down for a known hash (e.g. from a trace)
insight metric myapp <hash> -o json
insight trend myapp <hash> --since-hours 6   # top chart: mean time, lower: call volume
insight trend myapp <hash> --by total        # top chart: total time per bucket
insight trend myapp <hash> --by max          # top chart: max (slowest) per bucket
insight trend myapp <hash> -o json | jq '.buckets'
```

`trend` plots how a metric moves over time using stacked column charts: the tall
top chart plots the `--by` measure (`total`, `mean` (default), or `max` — derived
client-side from the raw per-bucket components count/total/max the server
returns), and the short lower chart plots call volume. `--by count` plots calls
as the headline chart on its own. The bucket resolution is chosen automatically
from the window (1m / 10m / 60m / 1d) and the chart is capped at ~60 columns wide.

### 3. Find expensive queries lacking a recent plan

```bash
insight missing-plans --by total                       # all apps, ranked by total time
insight missing-plans --by mean --since-hours 6        # rank by mean, wider window
insight missing-plans --app myapp                      # scope to one app
insight missing-plans --app myapp --older-than-hours 24 # "recent" = captured within 24h
insight missing-plans --by mean -i                     # interactive drill-down
```

### 4. Capture a query plan

```bash
# one hash  (--env comes right after the app: it sets which env to capture in)
insight capture myapp --env test <hash>

# several at once (space or comma separated, or repeated --hash)
insight capture myapp --env test hashA hashB hashC
insight capture myapp --env test hashA,hashB,hashC
insight capture --app myapp --env test --hash hashA --hash hashB

# pipe hashes straight from missing-plans
insight missing-plans --app myapp -n 10 -o json \
  | jq -r '.[].key' | insight capture myapp --env test --stdin

# one-shot: capture every expensive-and-unplanned query (capped by -n)
insight missing-plans --app myapp --env test -n 10 --capture --yes
```

Omitting `--env` requests the capture for **any environment**: it is delivered
to the app's next poll whichever environment it reports (shown as env `*` in
`insight pending`, with the actual env filled in once the plan is collected).
Pass `--env` to target a specific environment.

A capture is **not instant**: the app collects the bind values of the slowest
execution over a ~5-minute window before the EXPLAIN plan is forwarded back.
Wait ~6 minutes before checking, and the query must actually run in that window.

### 5. Check in-flight capture requests

```bash
insight pending                       # captures requested but not yet collected
insight pending --app myapp --env test
```

Capture requests are tracked durably on the server: each request is recorded
when made and cleared once its plan is ingested, so this view survives forwarder
polls and server restarts and covers the whole collection window. The `AGE`
column shows how long each request has been in flight; a request whose query
never executes ages out after ~15 minutes.

### 6. Inspect collected query plans

```bash
insight plans --app myapp --env test          # recently captured plans (tabular)
insight plans --hash <hash>                    # all plans for one query
insight plans --since-hours 6                  # captured in the last 6h
insight plan <id>                              # full SQL + bind values + EXPLAIN
insight plan <id> --raw                        # EXPLAIN plan text only
```

### 7. Inspect one app's metrics (with full SQL)

```bash
insight metrics --app myapp                    # ID, NAME, HASH, LOC
insight metrics --app myapp -o json            # includes full SQL text
insight metrics --app myapp --plan-capable
```

### 8. Scripting

```bash
# any command supports -o json (compact, empty = []); pipe to jq
insight top -o json | jq '.[] | {key, label, totalMicros}'
insight plans -n 5 --output json | jq '.[].label'
```

### Connection overrides (when not using persisted config)

```bash
# talk to a server directly instead of port-forwarding
insight plans --url http://localhost:8091 --app myapp --since-hours 24

# override the persisted target for a single call
insight top --context my-eks --namespace staging-core --service ebean-insight
```

## Running

During development (JVM):

```bash
mvn -pl cli,forwarder,api,client -am -DskipTests install
java -cp "cli/target/classes:$(mvn -o -q -pl cli dependency:build-classpath \
  -Dmdep.outputFile=/dev/stdout | tail -1)" \
  org.ebean.monitor.cli.InsightCli envs
```

As a native binary:

```bash
mvn -pl cli -Pnative -DskipTests package   # produces cli/target/insight
./cli/target/insight envs
```

The `native` profile uses `org.graalvm.buildtools:native-maven-plugin` with the
picocli `picocli-codegen` annotation processor (which emits the reachability
metadata picocli needs under native-image). Build it with a GraalVM JDK on the
`JAVA_HOME`. The build passes `--install-exit-handlers` so the `insight forward`
daemon's shutdown hook (which clears its advert and reaps the `kubectl` child)
still runs on Ctrl-C / SIGTERM in the native binary.

## Module layout

- `InsightCli` — root `@Command` + `main`.
- `ReferenceCommand` — renders the complete command reference from Picocli's command model.
- `ConnectionOptions` — shared `--url` / port-forward mixin.
- `ForwardRegistry` — reads/writes the daemon advert (`~/.insight/forward.properties`);
  target-scoped, pid- and reachability-checked discovery.
- `ForwardCommand` — the `insight forward` daemon (supervised tunnel + advert + clean shutdown).
- `Insight` — resolves the `Endpoint` (`--url` → daemon advert → `StaticEndpoint`,
  else a per-command `SupervisedForwarder`), builds the avaje `HttpClient`
  (`JsonbBodyAdapter`) and the generated typed clients (`PlansApiHttpClient`,
  `AppsApiHttpClient`, `EnvsApiHttpClient`), and owns the forwarder lifecycle
  (`AutoCloseable`).
- `PlansCommand`, `PlanCommand`, `CaptureCommand`, `AppsCommand`, `EnvsCommand`.
- `LoginCommand` / `LogoutCommand` / `WhoamiCommand` — OAuth2 (Cognito + PKCE)
  login, backed by `AuthConfig` (resolves the `auth-*` settings + builds
  `CognitoOidc`), `LoopbackReceiver` (loopback redirect capture),
  `BrowserLauncher` (AWT-free browser open), `TokenStore`/`TokenData`
  (`~/.insight/token.json`, `0600`) and `AuthSession` (bearer + silent refresh,
  injected by `Insight.open`).

The typed API clients and DTOs come from `ebean-insight-client` /
`ebean-insight-api` (generated from `api/src/main/openapi/v1.yaml`). The
port-forward machinery comes from `ebean-insight-forwarder`.
