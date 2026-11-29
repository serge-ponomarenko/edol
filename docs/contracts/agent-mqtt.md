# Agent MQTT Contract

Secure mode uses one Mosquitto broker with Dynamic Security for service
events and Agent traffic. Independent per-client credentials authenticate
clients over server-authenticated TLS. Agent client certificates are optional
in the architectural decision. The broker is a shared availability boundary.
The [pairing contract](agent-pairing.md) defines the separate HTTPS identity.

## One broker, separate identities

The production policy generator is `docker/mosquitto/initialize_security.py`.
It creates a NEW authority file exclusively, from seven distinct process-local
passwords of at least 32 characters. It stores salted PBKDF2 verifiers, never
plaintext. Its output is outside Git, in an operator-restricted directory
writable by the broker account. Never regenerate it over an existing file:
that file contains Agent authorities and revocation state too.

| Identity | Publish | Subscribe/receive |
| --- | --- | --- |
| `core-events` | `edolcore/#` | none |
| `hub-events` | none | `edolcore/#` |
| `notify-events` | none | Existing eleven declared printer/print topics |
| `ams-events` | none | `edolcore/ams`, `edolcore/print/ams` |
| `core-agent-ingress` | none | Three report topics below, across Agents |
| `core-agent-commands` | Two command topics below, across Agents | none |
| `core-agent-control` | Dynamic Security control request | Control response |
| `agent:{UUID}` | Own three report topics | Own two literal command topics |

All unspecified send, receive, subscribe and unsubscribe access is denied.
The control identity has broker-wide administrative impact, including service
accounts, and is never issued to firmware or a browser. Core uses this
identity only for narrow hard-coded Agent operations; protect and rotate its
deployment credential independently. Broker administration and its response
topic cannot be reached with an Agent or service-event credential.

Secure Agent client ID is exactly `edol-agent:{UUID}`; Dynamic Security binds
it to the username/password. Secure topics are:

- Agent publish: `edol/agent/v1/{UUID}/printer/report`, `/heartbeat`, `/events`.
- Agent subscribe/receive: `edol/agent/v1/{UUID}/commands/printer`, `/commands/agent`.

No tenant-selected topics, wildcard/shared Agent subscriptions, legacy Agent
namespace, `$SYS`, `$CONTROL`, or `edolcore` permissions are granted.
The secure listener disables retained messages, has an 8192-byte payload
limit and bounded connection/queue limits. Client MQTT remains 3.1.1 with
clean sessions; firmware publication remains QoS 0. Commands are not retained
or durable/offline-queued. A successful publish is not printer execution proof.

## Provisioning, retirement and recovery

Existing one-time pairing issues HTTPS identity only. Authenticated
`POST /api/agent/v1/mqtt/credentials` issues an independent random 32-byte
Base64url MQTT secret once. Device authentication supplies the persisted
Agent/tenant/printer binding; body/header identities cannot select it.
The route requires HTTPS and uses the existing no-store/stateless filter.

V11 adds forced-RLS `core.agent_mqtt_authorities`; it has lifecycle metadata,
not passwords, and deliberately retains tombstones after printer/Agent deletion.
The fixed metadata/reconciliation functions belong to the existing constrained
`core_agent_authenticator`, have no PUBLIC execution, and grant runtime no
role membership or RLS bypass. Accepted V10 is unchanged.

Provisioning commits `PROVISIONING` before broker side effects. It then locks
printer, active Agent and authority in that order, creates a role and client
without a password, sets the new password, and commits `READY` before returning
the secret. A concurrent retirement cannot silently reactivate the authority.
Uncertain provisioning is never retried to retrieve a secret. Expired
provisioning becomes revocation-pending after one minute and is reconciled.
Owner replacement is required after a lost response or storage failure.

Agent retirement and printer disable, mode/tenant change or deletion persist
`REVOKE_PENDING` in the same database transaction. Core immediately rejects
subsequent messages/commands. `disableClient` disconnects active broker sessions
and prevents reconnect. Only a confirmed response marks the tombstone revoked.
The reconciler retries every two seconds while Core is available. A broker or
Core outage can extend this interval: pending is not completed MQTT revocation.

Management revoke commits Core retirement, then flushes broker revocations.
Broker failure returns 503 and Hub shows pending. Replace issues no new code
until that flush succeeds; a concurrent new live pairing returns conflict.
Disabling the MQTT feature after credentials were issued does not complete
broker revocation. Management still checks durable pending obligations when
the MQTT component is absent: revoke returns 503, and Pair/Replace cannot issue
a new code until broker retirement is confirmed. Code creation repeats that
check under the printer lock, so a separate route cannot bypass the guard.
Packets/commands admitted before retirement may already be in flight; revoke
cannot undo a command already received or executed by a printer.

Firmware retains HTTPS identity and MQTT secret separately in `edol_agent_sec`.
It writes an attempt marker before the single provisioning POST and a readiness
marker after a complete MQTT-secret write. Re-pairing invalidates those MQTT
markers. Reconnect/restored firmware uses the retained MQTT secret, revalidates
TLS and resubscribes; network/auth failures do not erase identity or downgrade.
The secure default broker port is 8883; explicitly stored ports remain explicit.

## Core routing and service compatibility

Secure ingress parses the exact versioned topic, resolves an active usable
persisted authority, and opens its tenant scope before existing telemetry,
heartbeat or event processing. Contradictory top-level identity fields and
retained reports are rejected. The MQTT message does not carry authenticated
publisher metadata: this boundary depends on the tested broker ACL and Core's
exclusive access to its ingress account. Ownership never comes from payloads
or legacy `PrinterConnectionConfiguration.agentId`.

Secure command routing resolves the current authority from the persisted
tenant/printer binding. Home alone retains configured IDs, old topics and
trusted-network transport. Home NVS, HTTP routes, setup AP and portal procedure
are preserved. Local printer MQTT/FTPS/camera certificate verification remains
a separate, unchanged LAN limitation.

Service event topics, v2 publication and v2/v3 readers are unchanged. Their
secure Paho connections require `ssl://host:port`, credentials and hostname
verification. JVM trust comes from the default trust store or separately
configured JVM trust-store properties; private trust must be supplied to all
four services. A CA/SAN-valid connection must be checked from each service
network, including internal hostname `mqtt` where used.

`docker/deploy/dev_deploy.py` renders an explicit Home or secure instance into
protected external Compose JSON. Home selects `mosquitto/home.conf`; secure
selects `mosquitto/secure.conf` and its TLS-only listener, persistent authority
directory and separately provisioned certificates. The modes never share
database volumes or broker authority. See [operations](../operations.md) for
empty first initialization and data-preserving redeploys; no generic Compose base or
secure broker override is required.

Legacy private-CA Secure Dev uses the public Hub hostname for both Core HTTPS and raw MQTT TLS
(separate ports 443 and 18884). The broker certificate must validate the public
DNS name, the internal `mqtt` name and the configured LAN bind IP. Certificate
preparation retains the existing CA/server key and broker/device authority;
only the server certificate is replaced under the deployment lock after the
broker stops. Router/firewall forwarding and DNS-only public resolution are
separate operator responsibilities. MQTT over WebSockets or shared-port 443
routing is not part of the current firmware/deployment contract.

## Verification and rollback

Verify service traffic, per-Agent ACL isolation, denied unknown/revoked
credentials, foreign and wildcard topic rejection, spoofed identities,
active-session disconnect, broker restart persistence, Core routing,
provisioning/revoke failure handling and Home compatibility. Use isolated
broker authorities and synthetic commands disconnected from real printers.
Physical device evidence covers MQTT TLS rejection, reconnect, power-cycle
recovery and restoration under separately approved scope.

Rollback disables Agent features and restores the coordinated release/broker
configuration, preserving V11 and the latest authority/tombstone data. Never
restore stale authority data that revives revoked identities, remove migrations,
open anonymous secure access, erase NVS or flash implicitly. Home restoration
requires reviewing its saved destinations because it can resume legacy traffic.
Retire broker authorities while broker control is available before disabling
the MQTT component. A disabled feature alone does not close existing sockets;
an unfinished disconnection must remain explicitly pending.

## Public TLS deployment

New secure instance configurations select `mqtt_tls: public`; existing
private-CA configs remain explicit legacy configurations until upgraded.
Public mode obtains/installs a Let's Encrypt chain through the existing host
Certbot lifecycle. It uses the Hub DNS name by default for Agent HTTPS and raw
MQTT on separate external ports. Services use that certificate DNS name on an
instance-private Docker alias and internal port 8883; they no longer require a
private MQTT CA in a custom JVM truststore. Broker credentials and ACLs remain
unchanged. The Agent discovery response supplies the external MQTT endpoint.

Certificates renew independently of application releases. A release-owned
public root set in Agent permits leaf/key replacement and reinstallations
without rebuilding firmware. Restored identity data preserves pairing; lost
server identity data requires new pairing, not reflashing. Firmware supporting
only an installation's private CA needs a separately authorized migration.

## Agent and printer availability

An authenticated heartbeat proves Agent activity, not printer availability.
Core records successfully processed `print` objects separately. Printer evidence
expires after 60 seconds and is immediately invalidated by heartbeat flags showing
Wi-Fi loss, Bambu disconnection or unhealthy Bambu telemetry. Healthy heartbeats
and other Agent activity cannot establish ONLINE or extend printer freshness.
A new processed printer report restores ONLINE. Model-upload grace preserves only
an already observed, fresh printer for its bounded duration; explicit disconnect
invalidates that grace. Monitor and connectivity consumers share this decision.
Topics, credentials and event payload formats are unchanged, including for older
firmware. Notify continues to report Core's real state transitions.
