package com.morpheusdata.netbox.inventory

/**
 * Failure carrying a message key so the provider can localize it.
 */
class InventoryException extends RuntimeException {

	final String messageKey
	final List<String> messageArgs

	InventoryException(String messageKey, List<String> messageArgs) {
		super("${messageKey} ${messageArgs}".toString())
		this.messageKey = messageKey
		this.messageArgs = messageArgs
	}
}
