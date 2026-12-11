package com.morpheusdata.netbox.inventory

import com.morpheusdata.model.AccountIntegration
import groovy.json.JsonSlurper
import groovy.util.logging.Slf4j

import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

@Slf4j
class NetBoxInventorySource implements InventorySource {

	static final Duration HTTP_TIMEOUT = Duration.ofSeconds(15)
	static final int PAGE_SIZE = 1000
	static final String GPU_NODE_ROLE = 'gpu-node'
	// machine tokens stored in cluster value; readers format with the netbox.inventory.gpu.* keys
	static final String GPU_COMPLETE = 'complete'
	static final String GPU_PARTIAL = 'partial'
	static final String GPU_NONE = 'none'
	// Composer importer: device type custom field DEVICE_KIND; GPU children sit in parent device bays
	static final String GPU_KIND = 'GPU'
	static final String SOURCE_CHILDREN = 'children'
	static final String SOURCE_DEVICE_TYPE = 'deviceType'
	static final String SOURCE_NONE = 'none'

	@Override
	void verify(AccountIntegration integration) {
		netboxGet(integration, '/api/status/')
	}

	@Override
	InventorySnapshot fetch(AccountIntegration integration) {
		List<Map> deviceTypes = netboxList(integration, '/api/dcim/device-types/')
		List<String> gpuTypeIds = deviceTypes.findAll { isGpuType(it) }.collect { it.id.toString() }
		Map<String, List<Map>> data = [
			tenants: netboxList(integration, '/api/tenancy/tenants/'),
			sites: netboxList(integration, '/api/dcim/sites/'),
			racks: netboxList(integration, '/api/dcim/racks/'),
			deviceTypes: deviceTypes,
			nodes: netboxList(integration, "/api/dcim/devices/?role=${GPU_NODE_ROLE}"),
			gpuDevices: gpuTypeIds ? netboxList(integration, '/api/dcim/devices/?' + gpuTypeIds.collect { "device_type_id=${it}" }.join('&')) : [],
			deviceBays: gpuTypeIds ? netboxList(integration, '/api/dcim/device-bays/') : [],
			clusters: netboxList(integration, '/api/virtualization/clusters/')
		]
		return map(data)
	}

	static InventorySnapshot map(Map<String, List<Map>> data) {
		InventorySnapshot rtn = new InventorySnapshot()
		Map<Long, Map> deviceTypes = (data.deviceTypes ?: []).collectEntries { [(it.id as Long): it] }
		Map<Long, List<Integer>> gpuCountsByCluster = [:]
		Map<Long, Set<String>> missingTypesByCluster = [:]
		Map<Long, Map<String, Integer>> sourcesByCluster = [:]
		Map<Long, Map> gpuDevices = (data.gpuDevices ?: []).collectEntries { [(it.id as Long): it] }
		Map<Long, List<Map>> gpuChildrenByParent = [:]
		for(Map bay in data.deviceBays ?: []) {
			Map child = gpuDevices[bay.installed_device?.id as Long]
			if(child && bay.device?.id != null) {
				gpuChildrenByParent.computeIfAbsent(bay.device.id as Long) { [] } << child
			}
		}
		String shapeWarning = gpuShapeWarning(data.deviceTypes, data.deviceBays, data.gpuDevices, gpuChildrenByParent)
		if(shapeWarning) {
			log.warn(shapeWarning)
		}
		for(Map t in data.tenants ?: []) {
			rtn.records << new InventoryRecord(kind: 'tenant', externalId: t.id.toString(), name: t.name, keyValue: t.slug,
				value: t.custom_fields?.TENANT_UUID, accountMatchKeys: [t.slug, t.name].findAll().collect { it.toString() })
		}
		for(Map r in data.racks ?: []) {
			rtn.records << new InventoryRecord(kind: 'rack', externalId: r.id.toString(), name: r.name, xRef: r.site?.slug)
		}
		for(Map d in data.nodes ?: []) {
			Map dt = deviceTypes[d.device_type?.id as Long]
			if(gpuDevices.containsKey(d.id as Long) || isGpuType(dt)) {
				continue
			}
			List<Map> children = gpuChildrenByParent[d.id as Long] ?: []
			Integer gpuCount = children ? children.size() : gpuCountOf(dt)
			String gpuSource = children ? SOURCE_CHILDREN : (gpuCount != null ? SOURCE_DEVICE_TYPE : SOURCE_NONE)
			List<String> childModels = children.collect { (it.device_type?.model ?: deviceTypes[it.device_type?.id as Long]?.model)?.toString() }.findAll().unique().sort()
			String gpuModel = childModels ? childModels.join(', ') : d.custom_fields?.GPU_MODEL
			if(d.cluster?.id != null) {
				gpuCountsByCluster.computeIfAbsent(d.cluster.id as Long) { [] } << gpuCount
				Map<String, Integer> sources = sourcesByCluster.computeIfAbsent(d.cluster.id as Long) { new TreeMap<String, Integer>() }
				sources[gpuSource] = (sources[gpuSource] ?: 0) + 1
				if(gpuCount == null) {
					missingTypesByCluster.computeIfAbsent(d.cluster.id as Long) { new TreeSet<String>() } << (dt?.slug ?: d.device_type?.id?.toString() ?: InventoryWriter.NONE).toString()
				}
			}
			rtn.records << new InventoryRecord(kind: 'node', externalId: d.id.toString(), name: d.name, typeValue: d.role?.slug,
				keyValue: d.tenant?.slug, xRef: d.cluster?.name, flagValue: d.custom_fields?.PROVISIONED == true,
				numberValue: gpuCount != null ? gpuCount as Double : null, serverName: d.name,
				tenantMatchKeys: [d.tenant?.slug, d.tenant?.name].findAll().collect { it.toString() },
				rawData: [site: d.site?.slug, rack: d.rack?.name, deviceType: dt?.slug, gpuModel: gpuModel, gpuCountSource: gpuSource, status: d.status?.value])
		}
		for(Map c in data.clusters ?: []) {
			List<Integer> counts = gpuCountsByCluster[c.id as Long] ?: []
			Integer known = counts.findAll { it != null }.sum(0) as Integer
			rtn.records << new InventoryRecord(kind: 'cluster', externalId: c.id.toString(), name: c.name, typeValue: c.type?.slug,
				keyValue: c.tenant?.slug, value: gpuState(counts), numberValue: counts.any { it != null } ? known as Double : null,
				rawData: [nodes: counts.size(), nodesWithoutGpuCount: counts.count { it == null },
					missingGpuCountDeviceTypes: (missingTypesByCluster[c.id as Long] ?: []) as List,
					gpuCountSource: sourcesByCluster[c.id as Long] ?: [:]])
		}
		for(Map s in data.sites ?: []) {
			rtn.sites << new InventorySite(externalId: s.id.toString(), name: s.name, location: s.slug)
		}
		return rtn
	}

	static boolean isGpuType(Map deviceType) {
		def kind = deviceType?.custom_fields?.DEVICE_KIND
		return (kind instanceof Map ? kind.value : kind)?.toString()?.trim()?.equalsIgnoreCase(GPU_KIND)
	}

	// GPU kind types exist but no bay maps a GPU child to a parent: NetBox shape drifted from the Composer importer
	static String gpuShapeWarning(List<Map> deviceTypes, List<Map> deviceBays, List<Map> gpuDevices, Map<Long, List<Map>> gpuChildrenByParent) {
		if(!(deviceTypes ?: []).any { isGpuType(it) } || gpuChildrenByParent) {
			return null
		}
		return "NetBox has GPU device types but no device bay maps a GPU device to a parent (${(deviceBays ?: []).size()} bays, ${(gpuDevices ?: []).size()} GPU devices); GPU counts fall back to device type GPU_COUNT".toString()
	}

	static Integer gpuCountOf(Map deviceType) {
		def raw = deviceType?.custom_fields?.GPU_COUNT
		return raw != null ? raw as Integer : null
	}

	// complete: every node has a count; partial: some do; none: no node has one (or no nodes)
	static String gpuState(List<Integer> counts) {
		List<Integer> known = (counts ?: []).findAll { it != null }
		if(!known) {
			return GPU_NONE
		}
		return known.size() == counts.size() ? GPU_COMPLETE : GPU_PARTIAL
	}

	protected List<Map> netboxList(AccountIntegration integration, String path) {
		List<Map> rtn = []
		String sep = path.contains('?') ? '&' : '?'
		String next = "${path}${sep}limit=${PAGE_SIZE}".toString()
		while(next) {
			Map page = netboxGet(integration, next)
			rtn.addAll(page.results as List<Map>)
			next = page.next ? relativeNext(serviceUrl(integration), page.next as String) : null
		}
		return rtn
	}

	// follow next on the configured base URL only (keeps the token on that host), dropping any base path prefix NetBox echoes back
	static String relativeNext(String serviceUrl, String next) {
		URI nextUri = new URI(next)
		String basePath = new URI(serviceUrl?.replaceAll('/+$', '') ?: '').rawPath ?: ''
		String path = nextUri.rawPath
		if(basePath && path.startsWith(basePath + '/')) {
			path = path.substring(basePath.length())
		}
		return nextUri.rawQuery ? "${path}?${nextUri.rawQuery}".toString() : path
	}

	// the UI form saves plugin option types under config cm.plugin (PluginManagerService prefixes them); the API sets the domain fields
	static String serviceUrl(AccountIntegration integration) {
		return integration.serviceUrl ?: pluginConfig(integration)?.serviceUrl
	}

	static String serviceToken(AccountIntegration integration) {
		return integration.credentialData?.password ?: integration.serviceToken ?: pluginConfig(integration)?.serviceToken
	}

	protected static Map pluginConfig(AccountIntegration integration) {
		def cm = integration.getConfigMap()?.cm
		return cm instanceof Map && cm.plugin instanceof Map ? cm.plugin as Map : null
	}

	protected Map netboxGet(AccountIntegration integration, String path) {
		String base = serviceUrl(integration)?.trim()?.replaceAll('/+$', '')
		String token = serviceToken(integration)?.trim()
		if(!base) {
			throw new InventoryException(InventoryErrors.MISSING_URL, [])
		}
		if(!token) {
			throw new InventoryException(InventoryErrors.MISSING_TOKEN, [])
		}
		HttpRequest req = HttpRequest.newBuilder(URI.create(base + path))
			.timeout(HTTP_TIMEOUT)
			.header('Authorization', "Token ${token}".toString())
			.header('Accept', 'application/json')
			.GET().build()
		HttpResponse<String> resp = HttpClient.newBuilder().connectTimeout(HTTP_TIMEOUT).build().send(req, HttpResponse.BodyHandlers.ofString())
		if(resp.statusCode() != 200) {
			throw new InventoryException(InventoryErrors.HTTP, [resp.statusCode().toString(), path])
		}
		return new JsonSlurper().parseText(resp.body()) as Map
	}
}
