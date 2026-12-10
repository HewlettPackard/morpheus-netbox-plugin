package com.morpheusdata.netbox.inventory

import com.morpheusdata.model.AccountIntegration
import spock.lang.Specification

class NetBoxInventorySourcePagingSpec extends Specification {

	static final String BASE = 'http://netbox.example'

	// serves every endpoint from an in memory list, honoring limit/offset and returning absolute next links like NetBox
	static class FakeNetBox extends NetBoxInventorySource {

		Map<String, List<Map>> data
		List<String> calls = []
		String failOn

		@Override
		protected Map netboxGet(AccountIntegration integration, String path) {
			calls << path
			if(failOn && path.contains(failOn)) {
				throw new InventoryException(InventoryErrors.HTTP, ['500', path])
			}
			URI uri = new URI(path)
			Map<String, String> q = (uri.rawQuery ?: '').split('&').findAll().collectEntries { it.split('=', 2) as List }
			List<Map> all = data[uri.rawPath] ?: []
			int limit = q.limit as Integer
			int offset = (q.offset ?: '0') as Integer
			List<Map> page = all.subList(Math.min(offset, all.size()), Math.min(offset + limit, all.size()))
			String next = offset + limit < all.size() ? "${BASE}${uri.rawPath}?${q.findAll { it.key != 'offset' && it.key != 'limit' }.collect { "${it.key}=${it.value}&" }.join('')}limit=${limit}&offset=${offset + limit}" : null
			return [count: all.size(), next: next, results: page]
		}
	}

	static List<Map> devices(int n) {
		(1..n).collect { [id: it, name: "node${it}", device_type: [id: 1], role: [slug: 'gpu-node'], custom_fields: [:]] }
	}

	void "every endpoint follows next until exhausted, including more than 1000 rows"() {
		given:
		FakeNetBox nb = new FakeNetBox(data: [
			'/api/dcim/devices/': devices(2501),
			'/api/tenancy/tenants/': (1..1001).collect { [id: it, name: "t${it}", slug: "t${it}", custom_fields: [:]] },
			'/api/dcim/sites/': (1..3).collect { [id: it, name: "s${it}", slug: "s${it}"] },
			'/api/dcim/racks/': (1..1000).collect { [id: it, name: "r${it}"] },
			'/api/dcim/device-types/': [[id: 1, slug: 'xd670', custom_fields: [GPU_COUNT: 8]]],
			'/api/virtualization/clusters/': []
		])

		when:
		InventorySnapshot snap = nb.fetch(new AccountIntegration())

		then:
		snap.byKind('node').size() == 2501
		snap.byKind('node')*.externalId.toSet().size() == 2501
		snap.byKind('tenant').size() == 1001
		snap.byKind('rack').size() == 1000
		snap.sites.size() == 3
		nb.calls.count { it.startsWith('/api/dcim/devices/') } == 3
		nb.calls.count { it.startsWith('/api/tenancy/tenants/') } == 2
		nb.calls.count { it.startsWith('/api/dcim/racks/') } == 1
		nb.calls.find { it.startsWith('/api/dcim/devices/') && it.contains('offset=2000') }.contains('role=gpu-node')
	}

	void "a failure on a later page fails the whole fetch so nothing is written"() {
		given:
		FakeNetBox nb = new FakeNetBox(data: ['/api/dcim/devices/': devices(2500)], failOn: 'offset=2000')

		when:
		nb.fetch(new AccountIntegration())

		then:
		InventoryException e = thrown()
		e.messageKey == InventoryErrors.HTTP
		nb.calls.count { it.startsWith('/api/dcim/devices/') } == 3
	}
}
