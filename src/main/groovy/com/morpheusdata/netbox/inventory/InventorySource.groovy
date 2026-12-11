package com.morpheusdata.netbox.inventory

import com.morpheusdata.model.AccountIntegration

/**
 * Source of AI Factory inventory. NetBox today; an SSE Composer API can replace it
 * without changing the ReferenceData writer or its readers.
 */
interface InventorySource {

	/**
	 * Checks connectivity and credentials. Throws on failure.
	 */
	void verify(AccountIntegration integration) throws Exception

	/**
	 * Fetches the full inventory. Throws on any failure so callers keep the last good data.
	 */
	InventorySnapshot fetch(AccountIntegration integration) throws Exception
}
