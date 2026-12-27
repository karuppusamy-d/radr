# tools/region-builder/infra/hetzner - Ephemeral Hetzner Cloud build VMs

`hetzner.sh` is the Hetzner Cloud provider and init CLI called by `tools/region-builder/monthly-build.sh`. It provisions one ephemeral Docker-ready VM for a monthly region build, runs commands over SSH using a per-run ed25519 key, and deletes both the server and the key when the run exits.

## How it works

1. Before provisioning, `monthly-build.sh` calls `hetzner.sh vm-list` to warn if any earlier builder server (`app=ridehud,role=region-builder`) is still running.
2. `hetzner.sh vm-create` generates a fresh ed25519 SSH keypair inside `$RIDEHUD_VM_STATE_DIR`, registers the public key in Hetzner as `ridehud-builder-key-<run_id>`, creates a server from Hetzner's official `docker-ce` app image (Ubuntu 24.04 with Docker CE preinstalled) carrying labels `app=ridehud`, `role=region-builder`, and `run=<name>`, and saves the server IP and key name in `$RIDEHUD_VM_STATE_DIR`.
3. `hetzner.sh vm-wait` polls `docker info` over SSH until the daemon answers (up to 600 s by default).
4. `hetzner.sh vm-exec` base64-encodes each command string and executes it remotely under `bash -c` as `root`, preserving stdin (used for `git archive` streaming and R2 secret delivery), stdout, and exit codes across arbitrary shell quoting.
5. On exit, `monthly-build.sh`'s `EXIT` trap rescues build logs and calls `hetzner.sh vm-delete` (unless `--keep-server` is passed), which idempotently deletes both the server and its ephemeral SSH key.

## Defaults

| Setting | Default | Env override | Rationale |
|---|---|---|---|
| Server type | `ccx43` | `HETZNER_SERVER_TYPE` | 16 dedicated AMD vCPU, 64 GB RAM, 360 GB local NVMe; comfortably holds Planetiler (`RIDEHUD_JAVA_HEAP=24g`), Valhalla tile builds, and Geofabrik zone extracts without extra attached volumes |
| Location | `fsn1` (Falkenstein, DE) | `HETZNER_LOCATION` | Offers `ccx43`, sits next to Geofabrik's German mirrors for fast `.osm.pbf` downloads, and has Hetzner's standard EU pricing |
| Image | `docker-ce` | - | Hetzner's Ubuntu 24.04 app image with Docker CE preinstalled; avoids 60-90 s of cloud-init `apt` downloads and mirror flakes on boot |
| Spot / preemptible | Unsupported | - | Hetzner Cloud does not offer spot instances; passing `--spot` fails immediately |

## One-time setup

Install `hcloud` (`brew install hcloud` on macOS, or download from `https://github.com/hetznercloud/cli/releases`) and ensure `ssh`, `ssh-keygen`, and `python3` are on `PATH`.

Create a project-scoped Read & Write API token in the Hetzner Cloud Console (Project -> Security -> API Tokens -> Generate API Token -> Read & Write), export it in your shell (never commit it), and run `check`:

```sh
export HCLOUD_TOKEN="<your-read-write-token>"
sh tools/region-builder/infra/hetzner/hetzner.sh check
```

`check` verifies that `hcloud` is installed, `HCLOUD_TOKEN` authenticates cleanly, the configured location is reachable, and the server type (`ccx43` by default) is offered in that location.

## Running builds and managing orphans

Use `monthly-build.sh --provider hetzner` to run builds (dry-run first to inspect the exact commands):

```sh
tools/region-builder/monthly-build.sh --provider hetzner --regions in-goa,mc-monaco --dry-run
tools/region-builder/monthly-build.sh --provider hetzner --all-enabled
```

Inspect or clean up any servers or SSH keys left behind by `--keep-server` or a `SIGKILL`:

```sh
sh tools/region-builder/infra/hetzner/hetzner.sh status
sh tools/region-builder/infra/hetzner/hetzner.sh cleanup         # prompts before deleting
sh tools/region-builder/infra/hetzner/hetzner.sh cleanup --yes   # non-interactive reaper
```

## Logging in to a kept server

With `--keep-server` the driver leaves the server and its per-run state directory, which holds the only copy of the SSH key, and prints both commands you need:

```sh
RIDEHUD_VM_STATE_DIR=/var/folders/.../tmp.XXXX sh tools/region-builder/infra/hetzner/hetzner.sh ssh ridehud-builder-<run_id>
RIDEHUD_VM_STATE_DIR=/var/folders/.../tmp.XXXX sh tools/region-builder/infra/hetzner/hetzner.sh vm-delete ridehud-builder-<run_id>
```

The build tree is in `/srv/ridehud` (source in `src/`, packs and logs in `data/out/`). If the state directory is gone, `hetzner.sh cleanup` still deletes the server and key; there is no other way back in.

## Security

- `HCLOUD_TOKEN` is read solely from the environment by `hcloud`; it never appears in command-line arguments, logs, or files on the VM.
- The VM receives no Hetzner credentials and uses a fresh per-run ed25519 SSH key deleted on exit.
- R2 upload credentials are streamed by `monthly-build.sh` over SSH stdin into `/dev/shm` with mode `600` and removed immediately after publishing.

## Troubleshooting

| Symptom | Cause | Fix |
|---|---|---|
| `hetzner: HCLOUD_TOKEN is not set` | Token missing from environment | Export `HCLOUD_TOKEN` before running `hetzner.sh` or `monthly-build.sh` |
| `check`: server type not offered in location | Requested type is unavailable in that datacenter | Pass `--location nbg1` or `--location hel1` (or set `HETZNER_LOCATION`) |
| `vm-create`: `--spot is not supported` | `--spot` passed with `--provider hetzner` | Omit `--spot` on Hetzner, or use `--provider gcp --spot` |
| `vm-wait` times out after 600 s | Server failed to boot or SSH blocked on port 22 | Run `hetzner.sh status`, inspect console in Hetzner Cloud, then run `hetzner.sh cleanup` |
| Orphaned server warning at start | Previous run used `--keep-server` or was killed abruptly | Run `hetzner.sh status` and `hetzner.sh cleanup` |
