---
name: insight-cli
description: Use the ebean-insight `insight` CLI to inspect application metrics, captured query plans, plan changes, and API operations.
---

# Ebean Insight CLI

Use `insight` to query an ebean-insight server through its HTTP API. Do not
access the server database directly. For complete command syntax and options,
refer to [`README.md`](README.md) or run `insight reference`.

## Connecting

- Use the server URL and profile supplied by the user or project configuration;
  do not guess deployment URLs, Kubernetes namespaces, services, or contexts.
- For a direct server URL, use `--url <url>` or configure it with
  `insight config set url <url>`.
- For Kubernetes port-forwarding, configure the required namespace and service,
  then use `insight forward` to keep a shared tunnel open. The CLI can also
  start a per-command forward when no shared one is running.
- Use `insight setup <url>` to fetch the server's auth settings and sign in when
  OAuth is enabled. Use `insight config use <profile>` to switch configured
  targets.
- Never put credentials or tokens in commands, output, or this skill.

## Common workflows

### Find query metrics

```sh
insight apps
insight envs
insight metrics --app <app>
insight top --app <app> --env <env> --by label --sort total
insight metric <app> <hash>
insight trend <app> <hash>
```

`top` can rank across apps when `--app` is omitted. Use `insight describe
<terms>` to search the server's documented API operations and response schemas;
without terms it lists all operations.

### Inspect query plans

```sh
insight missing-plans --app <app> --env <env>
insight plans --app <app> --env <env>
insight plan <plan-id>
insight pending --app <app> --env <env>
```

Plan capture is an action that queues work for a reporting application, not an
immediate read. Only request captures when the user asks:

```sh
insight capture <app> --env <env> <hash>
```

Capture results may take several minutes to arrive. Use `pending` to check
requests that have not yet been collected, then `plans` or `plan` to inspect
the result.

### Review plan changes

```sh
insight changes --app <app> --env <env>
insight change <change-id>
```

## Output and discovery

- Data commands support `-o json`; pipe JSON to `jq` when filtering or
  formatting.
- Use `insight <command> --help` for command-specific options.
- Use `insight reference` for the full CLI reference.
- The server's OpenAPI document is available at `/api/openapi.json` and
  `/api/openapi.yaml`; `insight describe` reads the JSON document.
