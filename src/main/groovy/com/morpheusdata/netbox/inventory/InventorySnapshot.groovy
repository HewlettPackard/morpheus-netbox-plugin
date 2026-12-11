package com.morpheusdata.netbox.inventory

/**
 * Source neutral inventory, already mapped to the ReferenceData shape.
 */
class InventorySnapshot {

	List<InventoryRecord> records = []
	List<InventorySite> sites = []

	List<InventoryRecord> byKind(String kind) {
		return records.findAll { it.kind == kind }
	}
}

class InventoryRecord {

	String kind
	String externalId
	String name
	String keyValue
	String value
	String typeValue
	String xRef
	Boolean flagValue
	Double numberValue
	Map rawData
	// tenant: names or slugs to match a Morpheus account
	List<String> accountMatchKeys
	// node: Morpheus ComputeServer name to link
	String serverName
	// node: NetBox tenant slug and name; the server is looked up only in the matching Morpheus account
	List<String> tenantMatchKeys
}

class InventorySite {

	String externalId
	String name
	String location
}
