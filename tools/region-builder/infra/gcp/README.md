# tools/region-builder/infra/gcp - one Google Cloud VM per monthly build

Run [monthly-build.sh](../../monthly-build.sh) from your own machine. The [provider](gcp.sh) handles Google Cloud setup, provisioning, SSH and cleanup. The project and its network stay in place between runs. Each new VM starts with an empty build cache.

## How it works

1. The driver checks the working tree, warns about leftover builders and sets an exit trap before asking `gcp.sh vm-create` for one VM. Its labels are `app=ridehud`, `role=region-builder` and `run=<VM name>`.
2. A [Linux startup script](https://docs.cloud.google.com/compute/docs/instances/startup-scripts/linux) in instance metadata installs Ubuntu's [docker.io](https://packages.ubuntu.com/noble/docker.io) and [docker-buildx](https://packages.ubuntu.com/search?arch=arm64&keywords=docker-buildx) packages and enables Docker. It retries downloads and allows time for boot updates to release the package lock. The driver waits up to 600 seconds for `docker info` over SSH.
3. The driver streams `git archive HEAD tools/region-builder` over an IAP tunnel. It builds the Docker image once, runs the requested regions in sequence, then merges and publishes the catalog unless you chose `--skip-publish`. Work is under `/srv/ridehud` on the VM.
4. The driver brings the logs, reports, manifests and catalog back to `tools/region-builder/out/<run_id>/`. Its exit trap removes the R2 environment file, attempts log recovery on failure and deletes the VM and boot disk unless you used `--keep-server`. A lost connection or an interrupted driver can leave a billable VM behind. Check `gcp status` after a failure.

## Machine requirements

Use a dedicated billing-enabled project to isolate firewall rules, SSH metadata, quotas and cleanup. Check available CPU and disk capacity before starting a build.

Default choices and linked documentation checked 2026-12-20.

| Setting | Default | Reason |
|---|---|---|
| Zone | `us-central1-b`, Iowa | [Google lists C4A in this zone](https://docs.cloud.google.com/compute/docs/regions-zones). |
| Machine | `c4a-highmem-8`, 8 vCPUs and 64 GiB | [Axion Arm64](https://docs.cloud.google.com/compute/docs/general-purpose-machines) matches the tested builder architecture. The 24g Java heap leaves room for filesystem cache and other build work. |
| Boot and scratch disk | 200 GB Hyperdisk Balanced, 3,000 IOPS and 140 MiB/s | [C4A uses Hyperdisk](https://docs.cloud.google.com/compute/docs/instances/arm-on-compute). The disk holds Ubuntu, Docker layers, repeated-use downloads, working tiles and all output packs. The capacity is an estimate with headroom. Pinning the included performance limits avoids the [size-based defaults](https://docs.cloud.google.com/compute/docs/disks/hd-types/hyperdisk-balanced) that would add charges. |
| Image | `ubuntu-os-cloud/ubuntu-2404-lts-arm64` | The [Ubuntu 24.04 LTS family](https://docs.cloud.google.com/compute/docs/images/os-details) supplies current boot images with the guest environment and distribution Docker packages. The x86 alternative `n2d-highmem-8` uses `ubuntu-2404-lts-amd64` and Balanced Persistent Disk. |
| Provisioning | Standard on demand | A [Spot VM](https://docs.cloud.google.com/compute/docs/instances/spot) may disappear mid-build. With `--spot` the termination action is DELETE, including the auto-deleting boot disk. Even `--keep-server` cannot prevent preemption. Log recovery needs a reachable VM. |

Uploads to R2 and downloads back to your machine can incur [Google network data transfer charges](https://cloud.google.com/vpc/network-pricing). Check [Spot pricing](https://cloud.google.com/spot-vms/pricing) or the [calculator](https://cloud.google.com/products/calculator) for another configuration. A retained disk keeps accruing storage charges even if the VM is stopped.

## Set it up

Use a machine with the Google Cloud CLI, OpenSSH, Python 3.8+, Git, tar, base64 and Bash. Run the following from the repository root. Replace `my-ridehud-project` with the project ID. The setup operator needs permission to enable APIs and manage the network and firewall. The build operator needs VM administration and [IAP tunnel access](https://docs.cloud.google.com/iap/docs/using-tcp-forwarding), typically `roles/compute.instanceAdmin.v1` and `roles/iap.tunnelResourceAccessor`. If the project uses [OS Login](https://docs.cloud.google.com/compute/docs/oslogin/set-up-oslogin), grant `roles/compute.osAdminLogin` so noninteractive sudo works.

`gcloud compute ssh` logs in with `~/.ssh/google_compute_engine`, and gcloud creates it without a passphrase on first use. The build runs ssh without a terminal, so if your existing key has a passphrase, load it into ssh-agent before building: `ssh-add --apple-use-keychain ~/.ssh/google_compute_engine` on macOS (the keychain keeps the passphrase across reboots), `ssh-add ~/.ssh/google_compute_engine` elsewhere. `gcp check` and `vm-create` stop with that advice before any VM exists.

```sh
gcloud auth login
export RIDEHUD_GCP_PROJECT=my-ridehud-project
gcp() { sh tools/region-builder/infra/gcp/gcp.sh "$@"; }
mb() { tools/region-builder/monthly-build.sh --provider gcp "$@"; }

gcp check
gcp network
gcp status
mb --regions in-goa --skip-publish --dry-run
```

Both setup commands are safe to repeat. `check` verifies the active account and project, enables Compute Engine and IAP, checks the machine type and prints regional CPU and Hyperdisk quota usage and limits. Confirm at least eight available C4A vCPUs and 200 GiB of disk capacity. Quota and an offered machine type do not guarantee stock. `network` creates missing resources, checks the subnet's VPC and verifies the ingress rule. It stops if an existing configuration would admit other ingress.

The project comes from `--project`, then `RIDEHUD_GCP_PROJECT`, then the local gcloud project. Set it explicitly to avoid using an unrelated active project. Pass `--project` and `--zone` before the provider command, for example `gcp --zone us-central1-a check`. Export `RIDEHUD_GCP_ZONE` to apply a zone to setup, build and cleanup together. A zone in the same region can reuse the subnet. Choose a region before setup because the subnet's private range must be unique within the VPC.

When ready to incur charges, run a small build from a clean checkout with the builder committed. Configure [R2](../r2/README.md) before the publishing run.

```sh
mb --regions in-goa --skip-publish
mb --all-enabled
```

The driver accepts `--machine-type`, `--disk-gb` and `--spot`. The corresponding environment defaults are `RIDEHUD_GCP_MACHINE_TYPE`, `RIDEHUD_GCP_DISK_GB` and `RIDEHUD_GCP_SPOT=1`. Use the environment settings before `gcp check` to check another machine. Run `gcp plan ridehud-builder-example` to see the gcloud commands and billing line without calling a cloud API.

## Logging in and cleanup

Use `--keep-server` only while debugging. The machine continues running after logout. Copy its name from `gcp status` and use its zone.

```sh
gcp status
gcp ssh ridehud-builder-example
# On the VM
sudo journalctl -u google-startup-scripts.service
sudo docker info
sudo ls /srv/ridehud/data/out/logs
exit

# Back on your machine
gcp vm-delete ridehud-builder-example
gcp status
```

`gcp vm-delete NAME` checks both builder labels and the selected zone. A missing builder is already clean. **`gcp cleanup` covers every zone in the project**, including active runs and intentionally kept servers. It lists the candidates and asks for confirmation. `gcp cleanup --yes` bypasses that prompt. The network remains available for the next run.

## Security

- The custom `ridehud-builder-vpc` contains `ridehud-builder-subnet` (10.42.0.0/24). Its only ingress rule allows TCP port 22 from [Google's IAP range](https://docs.cloud.google.com/iap/docs/using-tcp-forwarding) (35.235.240.0/20). The ephemeral public IP provides outbound access to packages, sources, registries and R2. Check any organization-level policies separately.
- [VM creation](https://docs.cloud.google.com/sdk/gcloud/reference/compute/instances/create) uses `--no-service-account --no-scopes`. [gcloud compute ssh](https://docs.cloud.google.com/sdk/gcloud/reference/compute/ssh) manages the operator's local key and tunnels through IAP. The provider creates no per-run key. Restrict project access to trusted operators who may run commands as root.
- The remote command is base64-encoded to preserve Bash syntax. Anyone with access to process arguments can decode it. Keep secrets out of commands. The driver pipes the bucket-scoped R2 credentials through SSH stdin into a mode 600 file under `/dev/shm`. Keep the Cloudflare admin token out of the build shell.

## Troubleshooting

| Symptom | What to check |
|---|---|
| `Permission denied (publickey)`, or Docker not ready after 600 s | The gcloud SSH key has a passphrase and is not in ssh-agent. Run `ssh-add` as in Set it up. `vm-wait` prints the last SSH error when it gives up. |
| No project or inactive account | Run `gcloud auth login`, set `RIDEHUD_GCP_PROJECT` and run `gcp check`. Confirm billing is enabled. |
| Quota failure | Check the regional C4A and Hyperdisk rows. Free capacity or choose a smaller machine and reduce `RIDEHUD_JAVA_HEAP` accordingly. |
| Machine unavailable or `ZONE_RESOURCE_POOL_EXHAUSTED` | Try another C4A zone in Iowa. Export the zone for every command and rerun `gcp check`. |
| SSH fails or Docker times out | Confirm IAP access, the subnet and firewall with `gcp network`. Use a kept server to inspect the startup journal, apt locks, outbound connectivity, sudo and `sudo docker buildx version`. |
| Preemption or interrupted cleanup | Run `gcp status`, check the logs under `tools/region-builder/out/`, delete leftovers and retry failed regions using on-demand capacity. |

## Tests

The [provider tests](../../tests/test_gcp_sh.py) use a fake gcloud and a local shell to check command quoting, binary streams, exit status, secret handling, setup, timeouts and cleanup.
