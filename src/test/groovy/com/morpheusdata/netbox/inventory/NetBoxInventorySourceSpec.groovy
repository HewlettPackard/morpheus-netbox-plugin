package com.morpheusdata.netbox.inventory

import spock.lang.Specification
import spock.lang.Unroll

class NetBoxInventorySourceSpec extends Specification {

	@Unroll
	void "gpuState of #counts is #expected"() {
		expect:
		NetBoxInventorySource.gpuState(counts) == expected

		where:
		counts          | expected
		[8, 8, 4]       | 'complete'
		[8, 8, null]    | 'partial'
		[8, null, null] | 'partial'
		[null, null]    | 'none'
		[]              | 'none'
		null            | 'none'
	}

	@Unroll
	void "the bundle formats #key for readers as #expected"() {
		given:
		Properties bundle = new Properties().tap { load(NetBoxInventorySourceSpec.getResourceAsStream('/i18n/messages.properties')) }

		expect:
		new java.text.MessageFormat(bundle[key] as String).format(args as Object[]) == expected

		// string args, as the appliance localization service passes them
		where:
		key                                   | args              | expected
		'netbox.inventory.gpu.complete'       | ['20']            | '20 GPUs'
		'netbox.inventory.gpu.partial.one'    | ['16', '1', '3']  | '16+ GPUs (1 of 3 nodes has no GPU count)'
		'netbox.inventory.gpu.partial.other'  | ['8', '2', '3']   | '8+ GPUs (2 of 3 nodes have no GPU count)'
		'netbox.inventory.gpu.none'           | []                | 'unknown'
	}

	void "map builds records for every kind with GPU counts from the device type"() {
		given:
		Map data = [
			tenants: [[id: 1, name: 'Acme Research', slug: 'acme-research', custom_fields: [TENANT_UUID: 'tenant-acme-0001']]],
			sites: [[id: 3, name: 'AIF Lab Site', slug: 'aif-lab-site']],
			racks: [[id: 4, name: 'X1001', site: [slug: 'aif-lab-site']]],
			deviceTypes: [[id: 10, slug: 'xd670', custom_fields: [GPU_COUNT: 8]], [id: 11, slug: 'dl380a', custom_fields: [:]]],
			nodes: [
				[id: 21, name: 'n1', device_type: [id: 10], role: [slug: 'gpu-node'], tenant: [slug: 'acme-research'], cluster: [id: 7, name: 'acme-k8s'],
					custom_fields: [PROVISIONED: true, GPU_MODEL: 'H200'], site: [slug: 'aif-lab-site'], rack: [name: 'X1001'], status: [value: 'active']],
				[id: 22, name: 'n2', device_type: [id: 10], role: [slug: 'gpu-node'], cluster: [id: 7, name: 'acme-k8s'], custom_fields: [PROVISIONED: false]],
				[id: 23, name: 'n3', device_type: [id: 11], role: [slug: 'gpu-node'], cluster: [id: 7, name: 'acme-k8s'], custom_fields: [:]]
			],
			clusters: [[id: 7, name: 'acme-k8s', type: [slug: 'rke2'], tenant: [slug: 'acme-research']], [id: 8, name: 'empty']]
		]

		when:
		InventorySnapshot snap = NetBoxInventorySource.map(data)
		InventoryRecord n1 = snap.byKind('node').find { it.externalId == '21' }
		InventoryRecord n3 = snap.byKind('node').find { it.externalId == '23' }
		InventoryRecord cluster = snap.byKind('cluster').find { it.externalId == '7' }
		InventoryRecord empty = snap.byKind('cluster').find { it.externalId == '8' }
		InventoryRecord tenant = snap.byKind('tenant')[0]

		then:
		tenant.name == 'Acme Research'
		tenant.keyValue == 'acme-research'
		tenant.value == 'tenant-acme-0001'
		tenant.accountMatchKeys == ['acme-research', 'Acme Research']
		snap.byKind('rack')[0].xRef == 'aif-lab-site'
		n1.numberValue == 8d
		n1.flagValue
		n1.keyValue == 'acme-research'
		n1.serverName == 'n1'
		n1.tenantMatchKeys == ['acme-research']
		n1.rawData.gpuModel == 'H200'
		n1.rawData.deviceType == 'xd670'
		!snap.byKind('node').find { it.externalId == '22' }.flagValue
		n3.numberValue == null
		cluster.value == 'partial'
		cluster.numberValue == 16d
		cluster.rawData == [nodes: 3, nodesWithoutGpuCount: 1, missingGpuCountDeviceTypes: ['dl380a'], gpuCountSource: [deviceType: 2, none: 1]]
		cluster.typeValue == 'rke2'
		cluster.keyValue == 'acme-research'
		empty.value == 'none'
		empty.rawData == [nodes: 0, nodesWithoutGpuCount: 0, missingGpuCountDeviceTypes: [], gpuCountSource: [:]]
		empty.numberValue == null
		snap.sites*.externalId == ['3']
		snap.sites[0].location == 'aif-lab-site'
	}

	// Composer importer shape: H200 type (DEVICE_KIND GPU, subdevice_role child), children <node>-GPU<N> installed in bays "Slot <N>"
	static Map composerData() {
		Map h200 = [id: 30, model: 'H200', slug: 'h200', subdevice_role: [value: 'child'], custom_fields: [DEVICE_KIND: 'GPU']]
		Map xd670 = [id: 10, model: 'XD670', slug: 'xd670', subdevice_role: [value: 'parent'], custom_fields: [DEVICE_KIND: 'SERVER']]
		Map xd670c = [id: 12, model: 'XD670-C', slug: 'xd670-c', custom_fields: [DEVICE_KIND: 'SERVER', GPU_COUNT: 8]]
		Map dl = [id: 11, model: 'DL380a', slug: 'dl380a', custom_fields: [DEVICE_KIND: 'SERVER']]
		List<Map> children = []
		List<Map> bays = []
		long cid = 100
		for(Map parent in [[id: 21, name: 'node01'], [id: 22, name: 'node02']]) {
			for(int slot in 1..8) {
				Map child = [id: cid++, name: "${parent.name}-GPU${slot}".toString(), device_type: [id: 30, model: 'H200', slug: 'h200'], role: [slug: 'gpu'],
					parent_device: [id: parent.id, name: parent.name], custom_fields: [:]]
				children << child
				bays << [id: cid + 1000, name: "Slot ${slot}".toString(), device: [id: parent.id, name: parent.name], installed_device: [id: child.id, name: child.name]]
			}
		}
		bays << [id: 5000, name: 'Slot 9', device: [id: 21, name: 'node01'], installed_device: null]
		return [
			deviceTypes: [h200, xd670, xd670c, dl],
			nodes: [
				[id: 21, name: 'node01', device_type: [id: 10], role: [slug: 'gpu-node'], cluster: [id: 7, name: 'acme-k8s'], custom_fields: [GPU_MODEL: 'stale']],
				[id: 22, name: 'node02', device_type: [id: 10], role: [slug: 'gpu-node'], cluster: [id: 7, name: 'acme-k8s'], custom_fields: [:]],
				[id: 23, name: 'node03', device_type: [id: 12], role: [slug: 'gpu-node'], cluster: [id: 8, name: 'typed'], custom_fields: [GPU_MODEL: 'H100']],
				[id: 24, name: 'node04', device_type: [id: 11], role: [slug: 'gpu-node'], cluster: [id: 7, name: 'acme-k8s'], custom_fields: [:]],
				children[0]
			],
			gpuDevices: children,
			deviceBays: bays,
			clusters: [[id: 7, name: 'acme-k8s'], [id: 8, name: 'typed']]
		]
	}

	void "GPU count comes from installed GPU children, then the device type GPU_COUNT, else unknown"() {
		when:
		InventorySnapshot snap = NetBoxInventorySource.map(composerData())
		Map<String, InventoryRecord> nodes = snap.byKind('node').collectEntries { [(it.name): it] }
		InventoryRecord mixed = snap.byKind('cluster').find { it.externalId == '7' }
		InventoryRecord typed = snap.byKind('cluster').find { it.externalId == '8' }

		then:
		nodes.keySet() == ['node01', 'node02', 'node03', 'node04'] as Set
		nodes.node01.numberValue == 8d
		nodes.node01.rawData.gpuCountSource == 'children'
		nodes.node01.rawData.gpuModel == 'H200'
		nodes.node02.numberValue == 8d
		nodes.node03.numberValue == 8d
		nodes.node03.rawData.gpuCountSource == 'deviceType'
		nodes.node03.rawData.gpuModel == 'H100'
		nodes.node04.numberValue == null
		nodes.node04.rawData.gpuCountSource == 'none'
		mixed.value == 'partial'
		mixed.numberValue == 16d
		mixed.rawData == [nodes: 3, nodesWithoutGpuCount: 1, missingGpuCountDeviceTypes: ['dl380a'], gpuCountSource: [children: 2, none: 1]]
		typed.value == 'complete'
		typed.numberValue == 8d
	}

	void "GPU child devices are never listed as nodes"() {
		given:
		Map data = composerData()
		data.nodes = data.gpuDevices + [[id: 999, name: 'orphan-GPU1', device_type: [id: 30], role: [slug: 'gpu-node'], custom_fields: [:]]]

		expect:
		NetBoxInventorySource.map(data).byKind('node').isEmpty()
	}

	void "a gpu-node blade installed in a chassis bay is kept and counted"() {
		given:
		Map data = composerData()
		data.nodes << [id: 40, name: 'blade01', device_type: [id: 12], role: [slug: 'gpu-node'], parent_device: [id: 900, name: 'chassis01'],
			cluster: [id: 8, name: 'typed'], custom_fields: [:]]

		when:
		InventorySnapshot snap = NetBoxInventorySource.map(data)
		InventoryRecord blade = snap.byKind('node').find { it.name == 'blade01' }

		then:
		blade.numberValue == 8d
		snap.byKind('cluster').find { it.externalId == '8' }.numberValue == 16d
	}

	@Unroll
	void "DEVICE_KIND #kind is a GPU type regardless of case"() {
		expect:
		NetBoxInventorySource.isGpuType([custom_fields: [DEVICE_KIND: kind]]) == expected

		where:
		kind              | expected
		'GPU'             | true
		'gpu'             | true
		'Gpu '            | true
		[value: 'gpu']    | true
		'SERVER'          | false
		null              | false
	}

	void "lowercase gpu kind children are counted and never listed as nodes"() {
		given:
		Map data = composerData()
		data.deviceTypes[0].custom_fields.DEVICE_KIND = 'gpu'

		when:
		Map<String, InventoryRecord> nodes = NetBoxInventorySource.map(data).byKind('node').collectEntries { [(it.name): it] }

		then:
		nodes.keySet() == ['node01', 'node02', 'node03', 'node04'] as Set
		nodes.node01.rawData.gpuCountSource == 'children'
	}

	void "GPU kind types with no bay mapping a GPU child produce a shape warning with counts"() {
		given:
		Map data = composerData()

		expect:
		NetBoxInventorySource.gpuShapeWarning(data.deviceTypes, [[id: 1, device: [id: 21], installed_device: null]], data.gpuDevices, [:]) ==
			'NetBox has GPU device types but no device bay maps a GPU device to a parent (1 bays, 16 GPU devices); GPU counts fall back to device type GPU_COUNT'
		NetBoxInventorySource.gpuShapeWarning(data.deviceTypes, data.deviceBays, data.gpuDevices, [(21L): [[id: 100]]]) == null
		NetBoxInventorySource.gpuShapeWarning([[id: 11, custom_fields: [DEVICE_KIND: 'SERVER']]], [], [], [:]) == null
	}

	void "next links are made relative to the configured base url, including a path prefix"() {
		expect:
		NetBoxInventorySource.relativeNext(base, next) == expected

		where:
		base                           | next                                                                  | expected
		'https://nb.example'           | 'https://nb.example/api/dcim/devices/?limit=1000&offset=1000'         | '/api/dcim/devices/?limit=1000&offset=1000'
		'https://nb.example/netbox/'   | 'https://nb.example/netbox/api/dcim/devices/?limit=1000&offset=1000'  | '/api/dcim/devices/?limit=1000&offset=1000'
		'https://proxy.example/netbox' | 'http://internal:8000/netbox/api/dcim/racks/?offset=1000'             | '/api/dcim/racks/?offset=1000'
	}
}
