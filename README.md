# EDOL

EDOL is a self-hosted system for Bambu Lab printer monitoring, print history,
filament inventory, spool allocation, maintenance, camera/model media and
Telegram notifications. Core connects directly to a reachable printer or
through an EDOL Agent. AMS terminals support printer-scoped spool workflows.

![Demo](edol_demo.gif)

## Features

- Live printer status, print progress and camera snapshots.
- Print history with model previews, filament allocation and spool usage.
- Filament inventory organized by vendor, material and color, with remaining
  weight, purchase details and consumption costs.
- Multi-spool allocation for prints and printer-scoped AMS terminal workflows.
- Maintenance schedules based on printing hours or dates, with service history.
- Tenant-managed Telegram notifications and status images.
- Direct LAN printer connections or remote connections through an EDOL Agent.
- Home and Secure deployment modes, REST APIs and MQTT service events.

Use EDOL for a home workshop or a multi-printer installation where print history,
material accounting and maintenance need to stay together.

## Printer compatibility

EDOL integrates with Bambu Lab's local MQTT, FTPS and camera interfaces. It needs
the printer's LAN access code and network reachability from Core or an Agent.
It does not bypass Bambu Lab authorization or use Bambu Connect as a transport.

| Printer family | Models available in EDOL configuration | Verification scope |
| --- | --- | --- |
| A1 | A1, A1 Mini | Configurable; model/firmware-specific hardware acceptance required |
| P1 | P1P, P1S | P1S has owner-observed DIRECT and Agent operation; this does not validate every P1 firmware |
| X1 | X1, X1 Carbon | Configurable; model/firmware-specific hardware acceptance required |
| H2 | H2D | Configuration entry exists; full hardware compatibility is not established here |
| P2 | No dedicated model entry | Compatibility not established |

Camera support depends on the printer: Core implements both the legacy camera
protocol and RTSPS. Select the appropriate camera provider when adding a printer;
a model entry alone does not verify its camera, file access or command behavior.

### Firmware and Authorization Control

On firmware with Bambu Lab Authorization Control, use **LAN Only Mode with
Developer Mode enabled**, where supported, for access to the local interfaces
EDOL requires. Standard LAN mode and Cloud Connected mode can restrict third-party
access. See Bambu Lab's [third-party integration and Developer Mode explanation](https://blog.bambulab.com/updates-and-third-party-integration-with-bambu-connect/).
Check the settings available on your exact printer and firmware before deployment.

For existing installations, the previous README recorded these pre-Authorization
firmware reference points for Cloud Connected operation:

| Printer family | Historical firmware reference |
| --- | --- |
| A1 | `01.04.00.00` |
| P1 | `01.08.01.00` |
| X1 | `01.08.02.00` |
| H2 / P2 | No pre-Authorization version listed |

These values are retained as historical compatibility information, not a
maintained list of the latest supported firmware or a recommendation to downgrade.
They have not all been independently tested with the current EDOL release.
Newer firmware may work through LAN Only / Developer Mode; verify monitoring,
model download, camera and the operations you intend to use separately.

### Printer connection details

Add and edit printers in Hub. Keep the LAN access code in protected printer
settings; do not put it in Git, screenshots or shared logs.

| Setting | Meaning |
| --- | --- |
| Serial number | Printer identity used by the Bambu integration |
| Connection mode | `DIRECT` for Core-to-printer access; `AGENT` for an enrolled EDOL Agent |
| MQTT host / port | Printer LAN address and MQTT TLS port, normally `8883` |
| FTP host / port | Printer LAN address and implicit FTPS port `990` |
| Model directory | Printer-side folder containing print models; commonly root (empty) or `cache`, depending on model/firmware |
| LAN access code | Code from the printer's network settings |
| Camera provider | Legacy camera or RTSPS, as supported by the printer |

To inspect the printer's model directory with an FTPS client, connect to
`ftps://<printer-ip>:990` using **implicit TLS**, username `bblp` and the printer's
LAN access code as the password. List the folders to determine the model directory;
do not assume every model uses the same layout. This is the printer's FTPS
endpoint, separate from EDOL's own HTTPS and MQTT services.

## Current architecture

The Java 21 / Spring Boot 4 Maven reactor contains:

| Module | Responsibility |
| --- | --- |
| `edol-core-api` | Shared runtime and AMS DTOs |
| `edol-core` | Printer connections, telemetry, commands, agents and media |
| `edol-hub` | Web dashboard, users, tenants, inventory and print history |
| `edol-notify` | Tenant Telegram integration |
| `edol-ams` | AMS workflows and terminal enrollment |

PostgreSQL 17 stores application and identity data. Mosquitto handles MQTT.
Secure installations also run Keycloak with the bundled EDOL login theme.
See [architecture](docs/architecture.md) and [tenant ownership](docs/contracts/tenant-ownership.md).

## Choose an installation mode

| Mode | Intended use | Identity and access |
| --- | --- | --- |
| `home` | One owner on a trusted private network | Installation tenant; no OIDC registration; keep every endpoint private |
| `secure` | HTTPS access with multiple isolated tenants | Keycloak OIDC, verified email, OWNER membership, service identities and forced database RLS |

Secure Dev runs the public HTTPS/MQTT deployment path. The existing Agent
reconnected after the November 17 deployment without reflashing; current
telemetry and a camera frame were verified. The same code supports production,
but an existing private-CA production instance needs its own opt-in, certificate
bootstrap and direct MQTT DNS routing before deployment. Dev success does not
mean that production has already been migrated.

## Installation and deployment

For a step-by-step command walkthrough, start with
[Secure deployment: operator walkthrough](docs/operations.md#secure-deployment-operator-walkthrough).
It explains where to type commands, which values to enter, what success looks
like and what to do if a step fails. You do not need Java/Maven knowledge or a
host Java installation to deploy: Docker builds and runs the services.

| What you want to do | Start here |
| --- | --- |
| Install Secure Dev or production | [Choose environment and follow steps 1–7](docs/operations.md#step-1--connect-and-choose-exactly-one-environment) |
| Switch an existing instance from a private MQTT CA | [Existing configuration in step 4](docs/operations.md#step-4--create-a-new-configuration-or-upgrade-the-existing-one), then bootstrap and deploy |
| Update an already prepared instance through Gitea | [Step 6](docs/operations.md#step-6--deploy-through-gitea-or-directly-not-both) |
| Understand automatic certificate renewal | [Step 8](docs/operations.md#step-8--routine-updates-and-certificate-renewal) |
| Diagnose a failed deployment | [Step 9](docs/operations.md#step-9--if-a-command-fails) |
| Move legacy business data to Secure production | [Separate production cutover/import runbook](docs/operations.md#production-installation-and-cutover) |

The shared scripts support both Dev and Prod. They generate independent
passwords/configuration, build images, provision databases, apply migrations
and start services. Public TLS bootstrap obtains/installs certificates through
the existing Docker Certbot setup and attaches MQTT refresh to its existing
renewal timer. Normal Gitea deployment then needs no manual certificate copies
or Agent firmware build.

**One-time host preparation still matters:** Docker/Compose, nginx/Certbot,
public DNS, firewall/port forwarding and the private proxy network must exist.
EDOL scripts do not install a complete public entry point on a blank Linux
server. The walkthrough states the required interface and links the routing
templates; do not skip that preparation. Supply SMTP and ACME contact data in
the protected instance configuration.

Dev state lives under `/srv/edol-dev`; production state lives under `/srv/edol`.
The same hostname can carry HTTPS on 443 and raw MQTT on a separate forwarded
port (standard examples: Dev 18884, Prod 18885). It must resolve directly for
raw MQTT: use Cloudflare **DNS only**, or configure a separate DNS-only MQTT
hostname. Do not change a shared production hostname without coordinating the
HTTPS impact.

### Gitea workflow

- Dev: push the reviewed branch, then manually run `dev-secure-deploy` in Actions.
- Production: prepare its configuration/TLS and `EDOL_PROD_SSH_*` secrets first.
  A push/merge to `main` runs CI; successful build/Quality Gate starts
  `prod-deploy` automatically. A Dev run does not prepare production for you.
- A local commit is not a deployment. Do not run a direct server deployment
  concurrently with a Gitea job. [Exact commands and secret names](docs/operations.md#step-6--deploy-through-gitea-or-directly-not-both).

### Data and Agent continuity

Updates preserve accounts, printer bindings, broker identities, inventory,
history, installation keys and media. Never delete `instance.json`, reset
broker authority or run `docker compose down -v` to perform an update.
Production's built-in pre-migration backup remains part of deployment.

Agent validates server certificates against trusted public CA roots, rather
than pinning a short-lived server certificate. Firmware containing the supported
ISRG roots can survive certificate renewal and server redeployment without
reflashing. Reinstall with restored configuration/database/broker state also
preserves pairing. An empty replacement database needs a new pairing code,
not a different firmware image. Private-only firmware requires a separate trust
migration; a server cannot silently add roots to an existing ESP32.

### Home installation on a trusted LAN

Home has no public OIDC registration and must remain private. From a reviewed
Linux source checkout with Docker/Compose and Python available:

```bash
sudo install -d -m 0700 -o "$(id -un)" -g "$(id -gn)" /srv/edol
install -d -m 0700 /srv/edol/releases /srv/edol/home
python3 docker/deploy/init_config.py --environment prod --mode home \
  --output /srv/edol/home/instance.json
nano /srv/edol/home/instance.json
```

Set the actual private server address, unused ports/subnet and private
`hub_origin`; keep generated passwords. Then deploy from the same checkout:

```bash
python3 docker/deploy/dev_deploy.py deploy-prod --mode home \
  --config /srv/edol/home/instance.json --revision "$(git rev-parse HEAD)" \
  --source-generation "$(git rev-list --count HEAD)"
```

Open the configured private `hub_origin` and add your printer. Do not generate
a second config over an existing instance. [Home details](docs/operations.md#home-mode-and-healthchecks).

## Development

Use JDK 21, Maven and an available Docker daemon for migration/RLS tests:

```bash
mvn -B clean verify
python3 -B -m unittest discover -s docker/deploy/tests
node docker/keycloak/realm/validate-realm-schema.mjs
```

See [printer compatibility](#printer-compatibility) before connecting hardware.
Register connection details in Hub; old single-printer `BAMBU_*` environment
setup and NanoMQ Compose instructions are retired.

## Documentation

- [Operations](docs/operations.md): installation, ingress, updates, backups and migration.
- [Architecture](docs/architecture.md): services, storage and runtime flows.
- [Tenant ownership](docs/contracts/tenant-ownership.md): tenant boundaries and database isolation.
- [Agent pairing](docs/contracts/agent-pairing.md): Agent enrollment and lifecycle.
- [Agent MQTT](docs/contracts/agent-mqtt.md): broker identity and messaging contracts.

## Useful links

- [OpenBambuAPI](https://github.com/Doridian/OpenBambuAPI) — community documentation of Bambu interfaces and protocols.
- [bambu-printer-manager](https://synman.github.io/bambu-printer-manager/) — related printer-management tooling and API documentation.
- [SpoolEase](https://www.spoolease.io/index.html) — NFC filament-management project and hardware information.
- [SpoolEase source](https://github.com/yanshay/spoolease) — source code and build information.
- [Bambu Lab third-party integration](https://blog.bambulab.com/updates-and-third-party-integration-with-bambu-connect/) — vendor guidance on Authorization Control and Developer Mode.

These are reference and related-project links, not runtime dependencies of EDOL.
