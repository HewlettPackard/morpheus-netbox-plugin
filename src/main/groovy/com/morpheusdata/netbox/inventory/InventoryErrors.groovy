package com.morpheusdata.netbox.inventory

import com.morpheusdata.core.localization.MorpheusLocalizationService

class InventoryErrors {

	static final String NAME = 'netbox.inventory.label.name'
	static final String URL_LABEL = 'netbox.inventory.label.url'
	static final String TOKEN_LABEL = 'netbox.inventory.label.token'
	static final String TEMPLATE_SUMMARY = 'netbox.inventory.template.summary'
	static final String CONNECTION = 'netbox.inventory.error.connection'
	static final String REFRESH = 'netbox.inventory.error.refresh'
	static final String WRITE = 'netbox.inventory.error.write'
	static final String HTTP = 'netbox.inventory.error.http'
	static final String MISSING_URL = 'netbox.inventory.error.missingUrl'
	static final String MISSING_TOKEN = 'netbox.inventory.error.missingToken'
	static final String BULK = 'netbox.inventory.error.bulk'
	static final String MASTER_ONLY = 'netbox.inventory.error.masterOnly'
	static final String EMPTY = 'netbox.inventory.error.empty'
	static final String ACCOUNT_LOOKUP = 'netbox.inventory.error.accountLookup'
	static final String SUMMARY_SYNCED = 'netbox.inventory.summary.synced'
	static final String SUMMARY_TENANTS = 'netbox.inventory.summary.tenants'
	static final String SUMMARY_NODES = 'netbox.inventory.summary.nodes'
	static final String SUMMARY_GPUS = 'netbox.inventory.summary.gpus'
	static final String SUMMARY_GPUS_PARTIAL = 'netbox.inventory.summary.gpus.partial'
	static final String SUMMARY_GPUS_UNKNOWN = 'netbox.inventory.summary.gpus.unknown'
	static final String SUMMARY_CLUSTERS = 'netbox.inventory.summary.clusters'
	static final String SUMMARY_RACKS = 'netbox.inventory.summary.racks'
	static final String SUMMARY_SITES = 'netbox.inventory.summary.sites'
	static final String TEMPLATE_COUNTS = 'netbox.inventory.template.counts'
	static final String TEMPLATE_TRUNCATED = 'netbox.inventory.template.truncated'
	static final String TEMPLATE_UNAVAILABLE = 'netbox.inventory.template.unavailable'
	static final String SUMMARY_GPUS_ESTIMATE = 'netbox.inventory.summary.gpus.estimate'

	// some exceptions (ConnectException) carry no message
	static String describe(Throwable e, MorpheusLocalizationService localization = null) {
		if(e instanceof InventoryException && localization) {
			return localization.get(e.messageKey, e.messageArgs, e.messageKey)
		}
		return e?.message ?: e?.getClass()?.name
	}
}
