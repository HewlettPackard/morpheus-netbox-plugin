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
	static final String BULK = 'netbox.inventory.error.bulk'
	static final String MASTER_ONLY = 'netbox.inventory.error.masterOnly'
	static final String EMPTY = 'netbox.inventory.error.empty'
	static final String ACCOUNT_LOOKUP = 'netbox.inventory.error.accountLookup'

	// some exceptions (ConnectException) carry no message
	static String describe(Throwable e, MorpheusLocalizationService localization = null) {
		if(e instanceof InventoryException && localization) {
			return localization.get(e.messageKey, e.messageArgs, e.messageKey)
		}
		return e?.message ?: e?.getClass()?.name
	}
}
