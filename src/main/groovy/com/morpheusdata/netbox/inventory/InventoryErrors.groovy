package com.morpheusdata.netbox.inventory

class InventoryErrors {

	// some exceptions (ConnectException) carry no message
	static String describe(Throwable e) {
		return e?.message ?: e?.getClass()?.name
	}
}
