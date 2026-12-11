# Morpheus NetBox Plugin

The Morpheus NetBox Plugin integrates Morpheus with NetBox to provide IP address management (IPAM) using NetBox IP ranges and prefixes. The plugin communicates with the NetBox REST API to allocate and release IP addresses and synchronise network pools.

## Table of Contents

- [Features](#features)
- [Requirements](#requirements)
- [Repository structure](#repository-structure)
- [Building the plugin](#building-the-plugin)
- [License](#license)
- [Installing](#installing)
- [Detailed Usage Steps](#detailed-usage-steps)
- [API Endpoints](#api-endpoints)

---

## Features

### IP Address Management

Allocate and release IP addresses from NetBox IP ranges and prefixes within Morpheus. Supports automatic next-available IP selection from prefixes, manual IP entry, existing inventory import, and optional deprecation of IPs on deletion rather than hard delete.

### Cloud Sync

Morpheus synchronises the following NetBox resources for inventory:

- IP ranges (`/api/ipam/ip-ranges/`)
- Prefixes (`/api/ipam/prefixes/`)
- IP address allocations

### AI Factory Inventory

A **NetBox Inventory** integration (master tenant only) syncs tenants, racks, clusters and `gpu-node` devices into ReferenceData (categories `aif.netbox.tenant`, `aif.netbox.rack`, `aif.netbox.cluster`, `aif.netbox.node`; match `aif.netbox.%`) and NetBox sites into ComputeSite rows (code `aif.netbox.site.<id>`).

Node GPU count follows the Composer NetBox importer: the number of GPU child devices installed in the node's device bays (`/api/dcim/device-bays/` `device` and `installed_device`, where the child's device type has custom field `DEVICE_KIND` = `GPU`, such as `<node>-GPU<N>` of type H200). GPU model is the child device type model, else the device custom field `GPU_MODEL`. A node with no GPU children falls back to the device type custom field `GPU_COUNT`, else the count is unknown. Node `rawData.gpuCountSource` is `children`, `deviceType` or `none`; GPU child devices are never synced as nodes; `gpu-node` devices installed in a parent bay (blades) are. `DEVICE_KIND` is compared case-insensitively. When GPU device types exist but no bay maps a GPU child to a parent, refresh logs a warning with bay and GPU device counts.

A node row links to a Morpheus server (`refType` `ComputeServer`) only when the node has a NetBox tenant, that tenant matches a Morpheus account (by slug or name, as for tenant rows), and exactly one server in that account has the node's name. This relies on Composer naming the server like the NetBox device. Servers in other accounts are never linked, even with the same name. Node `rawData.linkStatus` gives the reason: `linked`, `noTenant`, `tenantUnmatched`, `noServer` or `ambiguous` (several servers share the name). The lookup is one name query per matched account per refresh.

Cluster GPU data is stored as structured values, never as display text:

- `value`: `complete` (every node has a GPU count), `partial` (some do) or `none` (no node has one, or no nodes)
- `numberValue`: sum of the known GPU counts (null for `none`)
- `rawData`: `nodes`, `nodesWithoutGpuCount`, `missingGpuCountDeviceTypes` (device type slugs of nodes with no GPU children and no `GPU_COUNT`), `gpuCountSource` (node count per source)

Readers format it with the plugin bundle keys: `netbox.inventory.gpu.complete` with `{0}` total (`20 GPUs`), `netbox.inventory.gpu.partial.one` or `.other` (by nodesWithoutGpuCount) with total, nodesWithoutGpuCount, nodes as strings (`16+ GPUs (1 of 3 nodes has no GPU count)`), and `netbox.inventory.gpu.none` (`unknown`).

Sync summary: a successful refresh sets the integration status message to the counts just written, for example `Synced 2 tenants, 3 GPU nodes (16+ GPUs), 1 cluster, 1 rack, 1 site` (keys `netbox.inventory.summary.*`, with `.one` and `.other` plural forms). The GPU text is the known total, with `+` when any node has no GPU count, or `unknown GPUs` when no node has one, followed by `(device type estimate)` when any node count came from the device type `GPU_COUNT`. A failed refresh keeps its error message. The integration detail page shows the same counts read from the stored rows and sites of the integration's account (one read bounded at 10000 rows, with a note when the bound is reached), so after a failure it still shows the last good data. If those reads fail, the page shows `Stored inventory counts unavailable` instead of counts. The detail page does not show last sync time or status: plugin-api 1.7 `AccountIntegration` carries neither; the integrations list shows them.

Limitations:

- The integration must belong to the master tenant; verify and refresh fail with an error otherwise, because tenant matching reads across tenants.
- Tenants are matched by name or subdomain through the user list (plugin-api 1.7 has no account service), so a tenant with no users does not match.
- A fetch or write failure keeps the last good data and sets the integration status to error. This includes a failed tenant lookup and an empty NetBox answer for a category (or sites) that has rows in Morpheus; emptying a category on purpose therefore needs its rows removed by hand.
- Verify and refresh fail before any request when the URL or API token is not set.
- Deleting the integration leaves its rows and sites in place.

---

## Requirements

| Requirement | Version |
|-------------|---------|
| Morpheus | 7.0.2 or later |
| Java | 11 or later |
| Gradle | Use the included Gradle wrapper (`./gradlew`) |

Additional prerequisites:

- A running NetBox instance accessible over HTTP or HTTPS from the Morpheus appliance
- A NetBox user account and API token with read/write access to IPAM objects
- Network access from the Morpheus appliance to the NetBox host on the configured port

---

## Repository structure

```
src/main/groovy/com/morpheusdata/netbox/
├── NetBoxPlugin.groovy    - Plugin entry point; registers NetBoxProvider
└── NetBoxProvider.groovy  - IPAMProvider implementation; IPAM operations, sync, OptionTypes
build.gradle, gradle.properties - Build configuration and plugin metadata
```

---

## Building the plugin

Run the following command to compile and package the plugin jar:

```bash
./gradlew clean build
```

The packaged jar will be written to `build/libs/`.

To execute tests, use the following command:

```bash
./gradlew test
```

---

## License

This project is licensed under the Apache License 2.0.

See the [LICENSE](LICENSE) file for details.

---

## Installing

1. Build the plugin (see [Building the plugin](#building-the-plugin)) or download a released jar.
2. In Morpheus, navigate to **Administration > Integrations > Plugins**.
3. Click **Add** and upload the `morpheus-netbox-plugin-<version>.jar` from `build/libs/`.
4. Navigate to **Infrastructure > Networks > IP Pools > Add** and select **NetBox** to configure the integration.

---

## Detailed Usage Steps

### Adding a NetBox IPAM Integration

1. Go to **Infrastructure > Networks > IP Pools > Add**.
2. Select **NetBox** as the pool server type.
3. Enter the **API Url** (e.g. `https://netbox.example.com/`), **Username**, **Password** (or a stored credential), and optionally an **API Token** for token-based authentication.
4. Optionally configure **Throttle Rate**, **Disable SSL SNI Verification**, **Inventory Existing**, **Deprecate on Delete**, and **Tags**.
5. Save. Morpheus connects to NetBox and syncs IP ranges and prefixes as network pools.

### Allocating an IP Address

When provisioning an instance on a network backed by a NetBox prefix, Morpheus calls the NetBox API to allocate the next available IP from that prefix. The IP is registered in NetBox with the instance details.

### Releasing an IP Address

When an instance is decommissioned, Morpheus either deletes the IP allocation from NetBox or sets it to deprecated, depending on the **Deprecate on Delete** setting.

---

## API Endpoints

This plugin communicates with the **NetBox REST API** at the configured service URL. Authentication uses an API token in the `Authorization: Token` header.

| Endpoint | Method | Purpose |
|----------|--------|---------|
| `api/ipam/ip-ranges/` | GET | List IP ranges |
| `api/ipam/prefixes/` | GET | List prefixes |
| `api/ipam/prefixes/{id}/available-ips/` | POST | Allocate next available IP from a prefix |
| `api/ipam/ip-addresses/` | GET | List IP addresses |
| `api/ipam/ip-addresses/` | POST | Create an IP address allocation |
| `api/ipam/ip-addresses/{id}/` | PUT | Update an IP address allocation |
| `api/ipam/ip-addresses/{id}/` | DELETE | Delete an IP address allocation |
