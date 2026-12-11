package com.morpheusdata.netbox.inventory

import groovy.util.logging.Slf4j

/**
 * Counts of synced inventory, built from a snapshot or from stored rows, and rendered with plural-safe keys.
 */
@Slf4j
class InventorySummary {

	int tenants
	int nodes
	int clusters
	int racks
	int sites
	long gpusKnown
	int nodesWithoutGpuCount
	int nodesFromDeviceType

	static InventorySummary of(InventorySnapshot snapshot) {
		return build(snapshot.records.collect { [it.kind, it.numberValue, it.rawData?.gpuCountSource] }, snapshot.sites.size())
	}

	// rows: [kind, numberValue, node gpuCountSource]
	static InventorySummary build(List<List> rows, int siteCount) {
		InventorySummary rtn = new InventorySummary(sites: siteCount)
		for(List row in rows) {
			switch(row[0]) {
				case 'tenant': rtn.tenants++; break
				case 'rack': rtn.racks++; break
				case 'cluster': rtn.clusters++; break
				case 'node':
					rtn.nodes++
					if(row[1] == null) {
						rtn.nodesWithoutGpuCount++
					} else {
						rtn.gpusKnown += (row[1] as Number).longValue()
					}
					if(row.size() > 2 && row[2] == NetBoxInventorySource.SOURCE_DEVICE_TYPE) {
						rtn.nodesFromDeviceType++
					}
					break
				default:
					log.warn("Unknown inventory category ${row[0]} ignored in summary")
			}
		}
		return rtn
	}

	String gpuText(Closure<String> localized) {
		String text = countText(localized)
		return nodesFromDeviceType > 0 ? localized(InventoryErrors.SUMMARY_GPUS_ESTIMATE, [text]) : text
	}

	protected String countText(Closure<String> localized) {
		if(nodes > 0 && nodesWithoutGpuCount == nodes) {
			return localized(InventoryErrors.SUMMARY_GPUS_UNKNOWN, null)
		}
		if(nodesWithoutGpuCount > 0) {
			return localized(InventoryErrors.SUMMARY_GPUS_PARTIAL, [gpusKnown.toString()])
		}
		return plural(localized, InventoryErrors.SUMMARY_GPUS, gpusKnown)
	}

	// args: tenants, GPU nodes, GPU text, clusters, racks, sites
	List<String> parts(Closure<String> localized) {
		[plural(localized, InventoryErrors.SUMMARY_TENANTS, tenants), plural(localized, InventoryErrors.SUMMARY_NODES, nodes), gpuText(localized),
			plural(localized, InventoryErrors.SUMMARY_CLUSTERS, clusters), plural(localized, InventoryErrors.SUMMARY_RACKS, racks),
			plural(localized, InventoryErrors.SUMMARY_SITES, sites)]
	}

	// args stay strings: the appliance formats them as Object[] and a choice pattern needs a Number
	protected static String plural(Closure<String> localized, String key, long count) {
		return localized(key + (count == 1 ? '.one' : '.other'), [count.toString()])
	}
}
