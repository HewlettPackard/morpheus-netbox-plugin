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
	String getName() { localized(InventoryErrors.NAME) }

	@Override
	String getCategory() { AccountIntegration.Category.cmdb.toString() }

	@Override
	Icon getIcon() { new Icon(path: 'netbox.svg', darkPath: 'netbox.svg') }

	@Override
	List<OptionType> getOptionTypes() {
		[
			new OptionType(name: 'URL', code: 'netbox-inventory-url', fieldName: 'serviceUrl', fieldContext: 'domain', fieldLabel: 'URL', fieldCode: InventoryErrors.URL_LABEL,
				inputType: OptionType.InputType.TEXT, required: true, displayOrder: 0),
			new OptionType(name: 'Token', code: 'netbox-inventory-token', fieldName: 'serviceToken', fieldContext: 'domain', fieldLabel: 'API Token', fieldCode: InventoryErrors.TOKEN_LABEL,
				inputType: OptionType.InputType.PASSWORD, required: true, displayOrder: 1)
		]
	}

	@Override
	HTMLResponse renderTemplate(AccountIntegration integration) {
		String name = integration.name?.replace('&', '&amp;')?.replace('<', '&lt;')?.replace('>', '&gt;')
		HTMLResponse.success("<p>${localized(InventoryErrors.TEMPLATE_SUMMARY, [name])}</p>".toString())
	}

	@Override
	ServiceResponse verifyAccountIntegration(AccountIntegration integration, Map opts) {
		if(!isMasterAccount(integration)) {
			String msg = localized(InventoryErrors.MASTER_ONLY)
			return ServiceResponse.error(msg, [account: msg])
		}
		try {
			source.verify(integration)
			return ServiceResponse.success(integration)
		} catch(Exception e) {
			String msg = InventoryErrors.describe(e, morpheus.services.localization)
			return ServiceResponse.error(localized(InventoryErrors.CONNECTION, [msg]), [serviceUrl: msg])
		}
	}

	@Override
	void refresh(AccountIntegration integration) {
		if(!isMasterAccount(integration)) {
			String msg = localized(InventoryErrors.MASTER_ONLY)
			log.error("${msg} (${integration.name})")
			morpheus.async.integration.updateAccountIntegrationStatus(integration, AccountIntegration.Status.error, msg).blockingAwait()
			return
		}
		InventorySnapshot snapshot
		try {
			snapshot = source.fetch(integration)
		} catch(Exception e) {
			// keep last good data: nothing is written when the fetch fails
			fail(integration, InventoryErrors.REFRESH, e)
			return
		}
		try {
			writer.write(integration.account, snapshot)
		} catch(Exception e) {
			fail(integration, InventoryErrors.WRITE, e)
			return
		}
		morpheus.async.integration.updateAccountIntegrationStatus(integration, AccountIntegration.Status.ok, null).blockingAwait()
	}

	// tenant matching and server links read across tenants, so only the master tenant may own this integration
	protected static boolean isMasterAccount(AccountIntegration integration) {
		return integration.account?.masterAccount == true
	}

	protected void fail(AccountIntegration integration, String key, Exception e) {
		String msg = localized(key, [InventoryErrors.describe(e, morpheus.services.localization)])
		log.error("${msg} (${integration.name})", e)
		morpheus.async.integration.updateAccountIntegrationStatus(integration, AccountIntegration.Status.error, msg).blockingAwait()
	}

	// key as fallback: getName runs at registration, possibly before plugin messages are merged
	protected String localized(String key, List<String> args = null) {
		return morpheus.services.localization.get(key, args, key)
	}
}
