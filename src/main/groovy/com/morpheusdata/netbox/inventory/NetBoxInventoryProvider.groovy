package com.morpheusdata.netbox.inventory

import com.morpheusdata.core.MorpheusContext
import com.morpheusdata.core.Plugin
import com.morpheusdata.core.providers.AbstractGenericIntegrationProvider
import com.morpheusdata.model.AccountIntegration
import com.morpheusdata.model.Icon
import com.morpheusdata.model.OptionType
import com.morpheusdata.response.ServiceResponse
import com.morpheusdata.views.HTMLResponse
import groovy.util.logging.Slf4j

/**
 * Syncs AI Factory inventory (tenants, sites, racks, clusters, GPU nodes) from NetBox into Morpheus (MORPH-22204).
 */
@Slf4j
class NetBoxInventoryProvider extends AbstractGenericIntegrationProvider {

	static final String PROVIDER_CODE = 'netbox-inventory'

	Plugin plugin
	MorpheusContext morpheus
	InventorySource source
	InventoryWriter writer

	NetBoxInventoryProvider(Plugin plugin, MorpheusContext morpheus, InventorySource source = new NetBoxInventorySource(), InventoryWriter writer = null) {
		this.plugin = plugin
		this.morpheus = morpheus
		this.source = source
		this.writer = writer ?: new InventoryWriter(morpheus)
	}

	@Override
	MorpheusContext getMorpheus() { morpheus }

	@Override
	Plugin getPlugin() { plugin }

	@Override
	String getCode() { PROVIDER_CODE }

	@Override
	String getName() { 'NetBox Inventory' }

	@Override
	String getCategory() { AccountIntegration.Category.cmdb.toString() }

	@Override
	Icon getIcon() { new Icon(path: 'netbox.svg', darkPath: 'netbox.svg') }

	@Override
	List<OptionType> getOptionTypes() {
		[
			new OptionType(name: 'URL', code: 'netbox-inventory-url', fieldName: 'serviceUrl', fieldContext: 'domain', fieldLabel: 'URL',
				inputType: OptionType.InputType.TEXT, required: true, displayOrder: 0),
			new OptionType(name: 'Token', code: 'netbox-inventory-token', fieldName: 'serviceToken', fieldContext: 'domain', fieldLabel: 'API Token',
				inputType: OptionType.InputType.PASSWORD, required: true, displayOrder: 1)
		]
	}

	@Override
	HTMLResponse renderTemplate(AccountIntegration integration) {
		HTMLResponse.success("<p>NetBox inventory: ${integration.name?.replace('&', '&amp;')?.replace('<', '&lt;')?.replace('>', '&gt;')}</p>".toString())
	}

	@Override
	ServiceResponse verifyAccountIntegration(AccountIntegration integration, Map opts) {
		try {
			source.verify(integration)
			return ServiceResponse.success(integration)
		} catch(Exception e) {
			String msg = InventoryErrors.describe(e)
			return ServiceResponse.error("NetBox connection failed: ${msg}".toString(), [serviceUrl: msg])
		}
	}

	@Override
	void refresh(AccountIntegration integration) {
		InventorySnapshot snapshot
		try {
			snapshot = source.fetch(integration)
		} catch(Exception e) {
			// keep last good data: nothing is written when the fetch fails
			fail(integration, 'NetBox refresh failed', e)
			return
		}
		try {
			writer.write(integration.account, snapshot)
		} catch(Exception e) {
			fail(integration, 'NetBox inventory write failed', e)
			return
		}
		morpheus.async.integration.updateAccountIntegrationStatus(integration, AccountIntegration.Status.ok, null).blockingAwait()
	}

	protected void fail(AccountIntegration integration, String prefix, Exception e) {
		String msg = "${prefix}: ${InventoryErrors.describe(e)}".toString()
		log.error("${msg} (${integration.name})", e)
		morpheus.async.integration.updateAccountIntegrationStatus(integration, AccountIntegration.Status.error, msg).blockingAwait()
	}
}
