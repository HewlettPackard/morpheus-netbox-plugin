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

		where:
		key                               | args      | expected
		'netbox.inventory.gpu.complete'   | [20]      | '20 GPUs'
		'netbox.inventory.gpu.partial'    | [16, 1, 3] | '16+ GPUs (1 of 3 nodes has no GPU count)'
		'netbox.inventory.gpu.partial'    | [8, 2, 3] | '8+ GPUs (2 of 3 nodes have no GPU count)'
		'netbox.inventory.gpu.none'       | []        | 'unknown'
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
		n1.rawData.gpuModel == 'H200'
		n1.rawData.deviceType == 'xd670'
		!snap.byKind('node').find { it.externalId == '22' }.flagValue
		n3.numberValue == null
		cluster.value == 'partial'
		cluster.numberValue == 16d
		cluster.rawData == [nodes: 3, nodesWithoutGpuCount: 1, missingGpuCountDeviceTypes: ['dl380a']]
		cluster.typeValue == 'rke2'
		cluster.keyValue == 'acme-research'
		empty.value == 'none'
		empty.rawData == [nodes: 0, nodesWithoutGpuCount: 0, missingGpuCountDeviceTypes: []]
		empty.numberValue == null
		snap.sites*.externalId == ['3']
		snap.sites[0].location == 'aif-lab-site'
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
