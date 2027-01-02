# tools/region-builder/infra - build VMs and the R2 bucket

The monthly region build runs on a VM that exists only for that run, then uploads the packs to a private Cloudflare R2 bucket. This folder holds the one-time setup for both ends, and the provider scripts that [`monthly-build.sh`](../monthly-build.sh) drives:

| Folder | What it sets up | Script |
|---|---|---|
| [`r2/`](r2/README.md) | The `ridehud-packs` bucket, its lifecycle rule and the builder's S3 key check | `r2.sh check`, `bucket`, `status`, `keys` |
| [`gcp/`](gcp/README.md) | A Google Cloud project's APIs, network and IAP SSH rule, and the per-run builder VM | `gcp.sh check`, `network`, `status`, `ssh`, `cleanup` |
| [`hetzner/`](hetzner/README.md) | A Hetzner Cloud project check and the per-run builder server | `hetzner.sh check`, `status`, `cleanup` |

Use GCP unless you already have a Hetzner Cloud account: the driver treats both the same, and only one is needed. Every command can be run again; it skips what exists. No script stores a credential on disk or passes one on a command line.

## Which provider

| | GCP (`--provider gcp`) | Hetzner (`--provider hetzner`) |
|---|---|---|
| Default VM | `c4a-highmem-8`: 8 Axion arm64 vCPU, 64 GB, in `us-central1-b`; 200 GB Hyperdisk Balanced | `ccx43`: 16 dedicated AMD vCPU, 64 GB, 360 GB NVMe, in `fsn1` |
| Image | Ubuntu 24.04; a startup script installs `docker.io` and `docker-buildx` | Hetzner's `docker-ce` app image |
| How you reach it | `gcloud compute ssh` through IAP; your gcloud login is the only credential | A throwaway SSH key made for the run, plus `HCLOUD_TOKEN` on your machine |
| Spot | `--spot` is cheaper ([Spot pricing](https://cloud.google.com/spot-vms/pricing) varies), but a preempted VM loses its unfinished regions | Not offered |

Use a dedicated GCP project to isolate firewall rules, SSH metadata and cleanup from other workloads.

## Set it up, in this order

From the repository root on your own machine.

### 1. R2 bucket (once)

```sh
r2() { sh tools/region-builder/infra/r2/r2.sh "$@"; }   # a function, so it works in zsh, bash and sh
export CLOUDFLARE_ACCOUNT_ID=...                         # dashboard, right-hand column of any zone or of R2
export CLOUDFLARE_API_TOKEN=...                          # admin token: see r2/README.md
r2 check      # the token verifies and can read R2
r2 bucket     # ridehud-packs, location hint apac, r2.dev access off, multipart cleanup after 1 day
```

Then create the builder's own S3 key in the dashboard, scoped to `ridehud-packs` with Object Read & Write only ([r2/README.md](r2/README.md) has the clicks), and check it:

```sh
export R2_ACCOUNT_ID=$CLOUDFLARE_ACCOUNT_ID R2_BUCKET=ridehud-packs
export R2_ACCESS_KEY_ID=... R2_SECRET_ACCESS_KEY=...
r2 keys       # writes, reads, lists and deletes one probe object through the builder image
```

`keys` runs the builder image's `check-r2`, so build the image once first (`tools/region-builder/build.sh list-regions`).

Keep the admin token out of later shells: the monthly build needs only the four `R2_*` variables.

### 2. VM provider (once)

GCP:

```sh
gcp() { sh tools/region-builder/infra/gcp/gcp.sh --project my-ridehud-project "$@"; }
ssh-add --apple-use-keychain ~/.ssh/google_compute_engine   # only if that key has a passphrase (macOS; plain ssh-add elsewhere)
gcp check     # signed in, SSH key usable without a prompt, project exists, compute and IAP APIs on, machine type offered, CPU quota
gcp network   # ridehud-builder-vpc, ridehud-builder-subnet, SSH from IAP only
```

Hetzner:

```sh
export HCLOUD_TOKEN=...                                  # project API token, Read & Write
sh tools/region-builder/infra/hetzner/hetzner.sh check
```

### 3. Dry run, then a small real run, then the month

```sh
mb() { tools/region-builder/monthly-build.sh --provider gcp --project my-ridehud-project "$@"; }
mb --all-enabled --dry-run                 # the plan, every command and the billing line; touches nothing
mb --regions in-goa --skip-publish         # a real VM and a real build, nothing uploaded
mb --all-enabled                           # the monthly run: builds, publishes, deletes the VM
```

Use `--skip-publish` to check VM setup, the image build and log retrieval before uploading to R2. Logs, manifests, build reports and `catalog.json` land in `tools/region-builder/out/<run_id>/`.

### Keeping the R2 keys out of files

[`.env.example`](../.env.example) lists the settings of a run. A `.env` file is fine for the staging bucket; for production, use the Keychain as below.

A publishing run needs `R2_ACCOUNT_ID`, `R2_ACCESS_KEY_ID`, `R2_SECRET_ACCESS_KEY` and `R2_BUCKET` in its environment, every time; the driver never stores them. On macOS, keep the two keys in the login Keychain and read them in the wrapper, so they exist only for each run and never in a file or your shell's exported environment:

```sh
# Once; each command asks for the value
security add-generic-password -a "$USER" -s ridehud-r2-access-key-id -w
security add-generic-password -a "$USER" -s ridehud-r2-secret-access-key -w
```

```sh
# In ~/.zshrc; the account ID and bucket name are not secret
export RIDEHUD_GCP_PROJECT=my-ridehud-project
mb() {
  R2_ACCOUNT_ID=<cloudflare account id> R2_BUCKET=ridehud-packs \
  R2_ACCESS_KEY_ID="$(security find-generic-password -a "$USER" -s ridehud-r2-access-key-id -w)" \
  R2_SECRET_ACCESS_KEY="$(security find-generic-password -a "$USER" -s ridehud-r2-secret-access-key -w)" \
  tools/region-builder/monthly-build.sh --provider gcp "$@"
}
```

## When something is left behind

The driver calls `vm-delete` from an `EXIT` trap unless you pass `--keep-server`. A failed deletion makes the run fail. Check for orphans after a cleanup failure, a lost laptop or a `SIGKILL`. Each provider lists and removes its builder VMs by label:

```sh
gcp status && gcp cleanup                                # asks first; --yes skips the prompt
sh tools/region-builder/infra/hetzner/hetzner.sh status
sh tools/region-builder/infra/hetzner/hetzner.sh cleanup
```

The driver also warns at the start of every run about any leftover builder VM.

With `--keep-server` the driver prints the exact commands to log in to the kept VM and to delete it. On Hetzner they carry the run's `RIDEHUD_VM_STATE_DIR`, the only copy of that run's SSH key.

## Security

- Build VMs carry no cloud credentials. On GCP they have no service account and no scopes; on Hetzner the API token never leaves your machine.
- The R2 S3 key reaches the VM over SSH stdin into a mode 600 file in `/dev/shm`, which the run deletes before it ends. It is never in a command line, an environment listing or a log.
- `r2.sh` hands the Cloudflare token to curl on stdin (`curl --config -`), never in argv.
- Inbound access to a build VM is SSH only: through Google's IAP range on GCP, and with a key made for that run alone on Hetzner.
- The bucket stays private. The app will download packs through a presigned-URL Worker with its own read-only key, not through a public r2.dev URL.
