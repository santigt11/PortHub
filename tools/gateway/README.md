# Report gateway

The service behind "send" for reports: [docs/report-gateway.md](../../docs/report-gateway.md) says what it does and why. Two copies are online: the **trial** (`--env trial`), switched off, and the **real one** (`--env live`) at `https://reports.needsome.space`, on since 2026-12-25. PortHub can send only in a build made with an address (below); releases have the real one's since 0.5.1. After changing `src/`, the real one needs `npx wrangler deploy --env live` too.

| File | What it does |
|---|---|
| `src/index.js` | Takes and deletes reports; every ten minutes deletes old ones and writes issues |
| `src/report.js` | What a report may contain, which ones are the same problem, how an issue looks |
| `src/clean.js` | Takes private details out again, with `ReportCleaner.kt`'s rules. Both are tested with `cleaner-cases.json` in the app's tests: change them together |
| `src/github.js` | Signs in as the GitHub App and writes issues |
| `migrations/` | The database |

## On this computer

```
npm install
npm test
```

The tests run the real service with a local database and a pretend GitHub (`test/helpers.js`). They reach nothing online.

To try PortHub's side, `node test/serve.js` runs the same service at `http://127.0.0.1:8787` with an empty database, and takes a few commands (`off`, `on`, `tick`, `show`). Build PortHub for it, and let the device reach this computer:

```
gradlew assembleRelease -Pporthub.reportsUrl=http://127.0.0.1:8787
adb reverse tcp:8787 tcp:8787
```

With `GATEWAY=http://127.0.0.1:8787` set, PortHub's unit tests (`SentReportTest`) also send every kind of report to it.

## What it needs online (later)

- A Cloudflare account, and a GitHub App with only **Issues: read and write**, installed on one repository. The trial and the real copy each get their own environment in `wrangler.jsonc`, database, app and repository.
- Two secrets, set by the owner with `npx wrangler secret put <name> --env <environment>`: `GITHUB_KEY` (the app's private key file as GitHub gives it) and `SENDER_KEY` (any long random text). They never go into this repository.
- The variables `GITHUB_REPO` (`owner/name`), `GITHUB_APP` (the app's id) and `GITHUB_INSTALLATION`.

### Setting up the trial

For the owner, about once. The first three are done in a browser:

1. **Cloudflare:** make a free account and confirm the email address. Open *Workers & Pages* once and choose a name for the `workers.dev` address when it asks.
2. **GitHub, a repository:** make a new **private** one for the trial, for example `porthub-reports-trial`, with issues on.
3. **GitHub, an app:** *Settings > Developer settings > GitHub Apps > New GitHub App*. Any name and homepage; take the tick off *Webhook: Active*; *Repository permissions > Issues: Read and write*, nothing else
   (GitHub adds *Metadata: Read-only* itself); *Only on this account*. Then *Credentials > Private keys > Generate a private key*, which downloads a `.pem` file, and *Install App* on **only** the trial repository.
   Note the App ID and the installation's number, which ends the address of the page after installing. Neither is secret. The `.pem` file is.
4. **On the computer with this repository**, in `tools/gateway`: `npx wrangler login`, and allow it in the browser.

The trial's environment in `wrangler.jsonc`, its database and the first upload are done. Next the owner sets the two secrets, without them passing through a chat or the repository:

```
cmd /c "npx wrangler secret put GITHUB_KEY --env trial < <the .pem file>"
npx wrangler secret put SENDER_KEY --env trial
```

### The switch

A new database starts **switched off**. The switch is one row, and works at once:

```
npx wrangler d1 execute DB --remote --env <environment> --command "UPDATE settings SET value = 'yes' WHERE name = 'open'"
```

## What PortHub sends

`POST /v1/reports` with JSON, 16 KB at most. Fields it doesn't know are refused, so nothing extra can slip in.

- Always: `v` (1), `consent` (1), `id` (random UUID), `kind`, `port`, `release`, `app`, `model`, `android`. Optional: `chip`, `gpu`, `driver`, `engine`, `words`.
- `kind: "play"`: `result`, optional `smooth` and `problems`, with `PlayReport`'s names.
- `kind: "problem"`: `type`, `abi`, optional `step`, `error`, `stack`.

| Answer | Meaning |
|---|---|
| 200 `accepted`, `duplicate` | It has the report |
| 400, 413 `refused` | It never will; `reason` says which field |
| 429, 503 `later`, `off` | Try again after `Retry-After` seconds |

`DELETE /v1/reports/<id>` deletes a report. `GET /v1/status` says whether it's open, and `stuck` when writing issues has failed or been cut off for an hour.
