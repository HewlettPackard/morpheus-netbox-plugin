package com.morpheusdata.netbox.inventory

import com.morpheusdata.core.BulkCreateResult
import com.morpheusdata.core.MorpheusAsyncServices
import com.morpheusdata.core.MorpheusContext
import com.morpheusdata.core.MorpheusServices
import com.morpheusdata.core.Plugin
import com.morpheusdata.core.integration.MorpheusIntegrationService
import com.morpheusdata.core.localization.MorpheusLocalizationService
import com.morpheusdata.core.synchronous.MorpheusSynchronousComputeSiteService
import com.morpheusdata.core.synchronous.MorpheusSynchronousReferenceDataService
import com.morpheusdata.core.synchronous.admin.MorpheusSynchronousAdminService
import com.morpheusdata.core.synchronous.admin.MorpheusSynchronousUserService
import com.morpheusdata.core.synchronous.compute.MorpheusSynchronousComputeServerService
import com.morpheusdata.model.Account
import com.morpheusdata.model.AccountIntegration
import com.morpheusdata.model.ReferenceData
import io.reactivex.rxjava3.core.Completable
import spock.lang.Specification

import java.text.MessageFormat

class NetBoxInventoryProviderSpec extends Specification {

	MorpheusContext morpheus = Mock()
	MorpheusAsyncServices async = Mock()
	MorpheusIntegrationService integrationService = Mock()
	MorpheusServices services = Mock()
	MorpheusSynchronousReferenceDataService referenceData = Mock()
	MorpheusSynchronousComputeSiteService computeSite = Mock()
	MorpheusSynchronousComputeServerService computeServer = Mock()
	MorpheusSynchronousAdminService admin = Mock()
	MorpheusSynchronousUserService userService = Mock()
	InventorySource source = Mock()
	List users = []
	// resolves keys from the plugin's own bundle, like the appliance does
	static final Properties BUNDLE = new Properties().tap { load(NetBoxInventoryProviderSpec.getResourceAsStream('/i18n/messages.properties')) }
	MorpheusLocalizationService localization = Stub() {
		get(_, _, _) >> { String key, List args, String fallback -> BUNDLE[key] ? new MessageFormat(BUNDLE[key] as String).format(args as Object[]) : fallback }
	}
	AccountIntegration integration = new AccountIntegration(name: 'nb', account: new Account(id: 1L, masterAccount: true))

	void setup() {
		morpheus.getAsync() >> async
		async.getIntegration() >> integrationService
		morpheus.getServices() >> services
		services.getReferenceData() >> referenceData
		services.getComputeSite() >> computeSite
		services.getComputeServer() >> computeServer
		services.getAdmin() >> admin
		services.getLocalization() >> localization
		admin.getUser() >> userService
		userService.list(_) >> { users }
		computeSite.list(_) >> []
	}

	NetBoxInventoryProvider provider() {
		new NetBoxInventoryProvider(Mock(Plugin), morpheus, source)
	}

	void "fetch failure keeps last good data and reports the exception class when it has no message"() {
		given:
		source.fetch(integration) >> { throw new ConnectException() }

		when:
		provider().refresh(integration)

		then:
		0 * referenceData._
		0 * computeSite.create(_)
		0 * computeSite.save(_)
		0 * computeSite.remove(_)
		1 * integrationService.updateAccountIntegrationStatus(integration, AccountIntegration.Status.error,
			'NetBox refresh failed: java.net.ConnectException') >> Completable.complete()
	}

	void "bad token keeps last good data and reports the HTTP status"() {
		given:
		source.fetch(integration) >> { throw new IllegalStateException('HTTP 403 from /api/tenancy/tenants/?limit=1000') }

		when:
		provider().refresh(integration)

		then:
		0 * referenceData._
		1 * integrationService.updateAccountIntegrationStatus(integration, AccountIntegration.Status.error,
			'NetBox refresh failed: HTTP 403 from /api/tenancy/tenants/?limit=1000') >> Completable.complete()
	}

	void "new rows get non null type keyValue value and a failed bulk create marks the integration in error"() {
		given:
		InventorySnapshot snap = new InventorySnapshot(records: [new InventoryRecord(kind: 'rack', externalId: '4', name: 'X1001')])
		source.fetch(integration) >> snap
		referenceData.list(_) >> []
		List<ReferenceData> created

		when:
		provider().refresh(integration)

		then:
		1 * referenceData.bulkCreate(_) >> { List args ->
			created = args[0]
			new BulkCreateResult<ReferenceData>('fail', 'not-null', [], created)
		}
		created.size() == 1
		created[0].category == 'aif.netbox.rack'
		created[0].code == 'aif.netbox.rack.4'
		created[0].type == 'string'
		created[0].keyValue == '_none'
		created[0].value == '_none'
		1 * integrationService.updateAccountIntegrationStatus(integration, AccountIntegration.Status.error,
			{ it.startsWith('NetBox inventory write failed: Saving aif.netbox.rack rows (create) failed: ') }) >> Completable.complete()
		0 * integrationService.updateAccountIntegrationStatus(integration, AccountIntegration.Status.ok, _)
	}

	void "existing rows are updated when changed, kept when unchanged, and removed when gone"() {
		given:
		ReferenceData same = new ReferenceData(externalId: '1', name: 'same', type: 'string', keyValue: '_none', value: '_none', category: 'aif.netbox.rack')
		ReferenceData changed = new ReferenceData(externalId: '2', name: 'old', type: 'string', keyValue: '_none', value: '_none', category: 'aif.netbox.rack')
		ReferenceData gone = new ReferenceData(externalId: '3', name: 'gone', type: 'string', keyValue: '_none', value: '_none', category: 'aif.netbox.rack')
		source.fetch(integration) >> new InventorySnapshot(records: [
			new InventoryRecord(kind: 'rack', externalId: '1', name: 'same'),
			new InventoryRecord(kind: 'rack', externalId: '2', name: 'new')
		])
		referenceData.list(_) >> { args -> args[0].filters.any { it.value == 'aif.netbox.rack' } ? [same, changed, gone] : [] }

		when:
		provider().refresh(integration)

		then:
		0 * referenceData.bulkCreate(_)
		1 * referenceData.bulkSave({ it*.externalId == ['2'] && it[0].name == 'new' }) >> new com.morpheusdata.core.BulkSaveResult<ReferenceData>(null, null, [changed], [])
		1 * referenceData.bulkRemove({ it*.externalId == ['3'] }) >> new com.morpheusdata.core.BulkRemoveResult<ReferenceData>(null, null, [])
		1 * integrationService.updateAccountIntegrationStatus(integration, AccountIntegration.Status.ok, null) >> Completable.complete()
	}

	void "a page failure mid fetch writes nothing and reports the localized HTTP error"() {
		given:
		NetBoxInventorySourcePagingSpec.FakeNetBox nb = new NetBoxInventorySourcePagingSpec.FakeNetBox(
			data: ['/api/dcim/devices/': NetBoxInventorySourcePagingSpec.devices(2500)], failOn: 'offset=2000')
		NetBoxInventoryProvider provider = new NetBoxInventoryProvider(Mock(Plugin), morpheus, nb)

		when:
		provider.refresh(integration)

		then:
		0 * referenceData._
		0 * computeSite.create(_)
		0 * computeSite.remove(_)
		1 * integrationService.updateAccountIntegrationStatus(integration, AccountIntegration.Status.error,
			{ it ==~ /NetBox refresh failed: HTTP 500 from \/api\/dcim\/devices\/\?role=gpu-node&limit=1000&offset=2000/ }) >> Completable.complete()
	}

	void "names, labels and the connection error come from the bundle"() {
		given:
		source.verify(integration) >> { throw new InventoryException(InventoryErrors.HTTP, ['403', '/api/status/']) }
		NetBoxInventoryProvider provider = provider()

		when:
		def resp = provider.verifyAccountIntegration(integration, [:])

		then:
		provider.name == 'NetBox Inventory'
		provider.optionTypes*.fieldCode == ['netbox.inventory.label.url', 'netbox.inventory.label.token']
		!resp.success
		resp.msg == 'NetBox connection failed: HTTP 403 from /api/status/'
		resp.errors.serviceUrl == 'HTTP 403 from /api/status/'
	}

	void "the reader category match carries the trailing wildcard"() {
		expect:
		InventoryWriter.CATEGORY_MATCH == 'aif.netbox.%'
	}

	void "nodes link only to a server in their own tenant account, with one name query per account"() {
		given:
		source.fetch(integration) >> new InventorySnapshot(records: [
			new InventoryRecord(kind: 'node', externalId: '1', name: 'n1', serverName: 'n1', tenantMatchKeys: ['acme-research', 'Acme Research']),
			new InventoryRecord(kind: 'node', externalId: '2', name: 'dup', serverName: 'dup', tenantMatchKeys: ['acme-research']),
			new InventoryRecord(kind: 'node', externalId: '3', name: 'n3', serverName: 'n3', tenantMatchKeys: ['acme-research']),
			new InventoryRecord(kind: 'node', externalId: '4', name: 'b1', serverName: 'b1', tenantMatchKeys: ['beta']),
			new InventoryRecord(kind: 'node', externalId: '5', name: 'n1', serverName: 'n1', tenantMatchKeys: ['nomatch-labs']),
			new InventoryRecord(kind: 'node', externalId: '6', name: 'n1', serverName: 'n1', tenantMatchKeys: [])
		])
		users = [new com.morpheusdata.model.User(account: new Account(id: 5L, name: 'Acme Research', subdomain: 'acme-research')),
			new com.morpheusdata.model.User(account: new Account(id: 6L, name: 'Beta'))]
		referenceData.list(_) >> []
		List<com.morpheusdata.core.data.DataQuery> queries = []
		List<ReferenceData> created

		when:
		provider().refresh(integration)
		Map<String, ReferenceData> rows = created.collectEntries { [(it.externalId): it] }
		Closure status = { String id -> new groovy.json.JsonSlurper().parseText(rows[id].rawData).linkStatus }

		then:
		2 * computeServer.list(_) >> { args ->
			com.morpheusdata.core.data.DataQuery q = args[0]
			queries << q
			Long acct = q.filters.find { it.name == 'account.id' }.value as Long
			List<String> names = q.filters.find { it.name == 'name' && it.operator == 'in' }.value as List<String>
			// n1 also exists in Beta (6) and in the master account (1); only Acme (5) may be used for Acme nodes
			List all = [[5L, 161L, 'n1'], [5L, 7L, 'dup'], [5L, 8L, 'dup'], [6L, 300L, 'n1'], [6L, 301L, 'b1'], [1L, 400L, 'n1']]
			all.findAll { it[0] == acct && it[2] in names }.collect { new com.morpheusdata.model.ComputeServer(id: it[1], name: it[2]) }
		}
		queries.collect { q -> q.filters.find { it.name == 'account.id' }.value }.toSet() == [5L, 6L] as Set
		queries.find { q -> q.filters.find { it.name == 'account.id' }.value == 5L }.filters.find { it.name == 'name' }.value == ['n1', 'dup', 'n3']
		0 * computeServer.find(_)
		1 * referenceData.bulkCreate(_) >> { List args ->
			created = args[0]
			new BulkCreateResult<ReferenceData>(null, null, created, [])
		}
		rows['1'].refType == 'ComputeServer'
		rows['1'].refId == '161'
		status('1') == 'linked'
		rows['2'].refId == null
		status('2') == 'ambiguous'
		rows['3'].refId == null
		status('3') == 'noServer'
		rows['4'].refId == '301'
		rows['5'].refId == null
		status('5') == 'tenantUnmatched'
		rows['6'].refId == null
		status('6') == 'noTenant'
		1 * integrationService.updateAccountIntegrationStatus(integration, AccountIntegration.Status.ok, null) >> Completable.complete()
	}

	void "a same named server in another tenant is not linked"() {
		given:
		source.fetch(integration) >> new InventorySnapshot(records: [
			new InventoryRecord(kind: 'node', externalId: '1', name: 'node01', serverName: 'node01', tenantMatchKeys: ['acme-research'])
		])
		users = [new com.morpheusdata.model.User(account: new Account(id: 5L, name: 'Acme Research', subdomain: 'acme-research'))]
		referenceData.list(_) >> []
		List<ReferenceData> created

		when:
		provider().refresh(integration)

		then:
		1 * computeServer.list({ it.filters.find { f -> f.name == 'account.id' }.value == 5L }) >> []
		0 * computeServer.list(_)
		1 * referenceData.bulkCreate(_) >> { List args ->
			created = args[0]
			new BulkCreateResult<ReferenceData>(null, null, created, [])
		}
		created[0].refId == null
		new groovy.json.JsonSlurper().parseText(created[0].rawData).linkStatus == 'noServer'
		1 * integrationService.updateAccountIntegrationStatus(integration, AccountIntegration.Status.ok, null) >> Completable.complete()
	}

	void "a failed site create marks the integration in error instead of reporting ok"() {
		given:
		source.fetch(integration) >> new InventorySnapshot(sites: [new InventorySite(externalId: '3', name: 'Lab', location: 'lab')])
		referenceData.list(_) >> []

		when:
		provider().refresh(integration)

		then:
		1 * computeSite.create(_) >> null
		1 * integrationService.updateAccountIntegrationStatus(integration, AccountIntegration.Status.error,
			'NetBox inventory write failed: Saving aif.netbox.site. rows (create) failed: aif.netbox.site.3') >> Completable.complete()
		0 * integrationService.updateAccountIntegrationStatus(integration, AccountIntegration.Status.ok, _)
	}

	void "a non master tenant cannot verify or refresh and nothing is read or written"() {
		given:
		AccountIntegration sub = new AccountIntegration(name: 'nb', account: new Account(id: 2L, masterAccount: false))
		NetBoxInventoryProvider provider = provider()

		when:
		def resp = provider.verifyAccountIntegration(sub, [:])
		provider.refresh(sub)

		then:
		!resp.success
		resp.msg == 'NetBox inventory integrations can only be created in the master tenant'
		0 * source._
		0 * referenceData._
		0 * userService._
		0 * computeServer._
		1 * integrationService.updateAccountIntegrationStatus(sub, AccountIntegration.Status.error,
			'NetBox inventory integrations can only be created in the master tenant') >> Completable.complete()
	}

	void "tenant lookup is paged with a bounded max"() {
		given:
		source.fetch(integration) >> new InventorySnapshot(records: [new InventoryRecord(kind: 'tenant', externalId: '1', name: 'Acme', accountMatchKeys: ['acme'])])
		referenceData.list(_) >> []
		List<com.morpheusdata.core.data.DataQuery> queries = []
		List<ReferenceData> created

		when:
		provider().refresh(integration)

		then:
		2 * userService.list(_) >> { args ->
			queries << args[0]
			queries.size() == 1 ? (1..InventoryWriter.USER_PAGE_SIZE).collect { new com.morpheusdata.model.User(account: new Account(id: 99L, name: 'other')) } :
				[new com.morpheusdata.model.User(account: new Account(id: 5L, name: 'Acme'))]
		}
		queries*.max == [InventoryWriter.USER_PAGE_SIZE, InventoryWriter.USER_PAGE_SIZE]
		queries*.offset == [0L, InventoryWriter.USER_PAGE_SIZE]
		1 * referenceData.bulkCreate(_) >> { List args ->
			created = args[0]
			new BulkCreateResult<ReferenceData>(null, null, created, [])
		}
		created[0].refType == 'Account'
		created[0].refId == '5'
		1 * integrationService.updateAccountIntegrationStatus(integration, AccountIntegration.Status.ok, null) >> Completable.complete()
	}

	void "an empty NetBox answer next to existing rows keeps the rows and reports an error"() {
		given:
		ReferenceData rack = new ReferenceData(externalId: '4', name: 'X1001', type: 'string', keyValue: '_none', value: '_none', category: 'aif.netbox.rack')
		source.fetch(integration) >> new InventorySnapshot(records: [new InventoryRecord(kind: 'tenant', externalId: '1', name: 't')])
		referenceData.list(_) >> { args -> args[0].filters.any { it.value == 'aif.netbox.rack' } ? [rack] : [] }

		when:
		provider().refresh(integration)

		then:
		0 * referenceData.bulkRemove(_)
		0 * referenceData.bulkCreate(_)
		0 * referenceData.bulkSave(_)
		0 * computeSite.remove(_)
		1 * integrationService.updateAccountIntegrationStatus(integration, AccountIntegration.Status.error,
			'NetBox inventory write failed: NetBox returned no aif.netbox.rack while 1 exist in Morpheus; kept existing data') >> Completable.complete()
		0 * integrationService.updateAccountIntegrationStatus(integration, AccountIntegration.Status.ok, _)
	}

	void "an empty site list next to existing sites keeps them"() {
		given:
		source.fetch(integration) >> new InventorySnapshot()
		referenceData.list(_) >> []

		when:
		provider().refresh(integration)

		then:
		computeSite.list(_) >> [new com.morpheusdata.model.ComputeSite(code: 'aif.netbox.site.3', name: 'Lab')]
		0 * computeSite.remove(_)
		1 * integrationService.updateAccountIntegrationStatus(integration, AccountIntegration.Status.error,
			{ it.contains('NetBox returned no aif.netbox.site.') }) >> Completable.complete()
	}

	void "a failed tenant lookup keeps existing account links and reports an error"() {
		given:
		ReferenceData tenant = new ReferenceData(externalId: '1', name: 'Acme', type: 'string', keyValue: 'acme', value: '_none',
			category: 'aif.netbox.tenant', refType: 'Account', refId: '5')
		source.fetch(integration) >> new InventorySnapshot(records: [new InventoryRecord(kind: 'tenant', externalId: '1', name: 'Acme', keyValue: 'acme', accountMatchKeys: ['acme'])])
		referenceData.list(_) >> { args -> args[0].filters.any { it.value == 'aif.netbox.tenant' } ? [tenant] : [] }

		when:
		provider().refresh(integration)

		then:
		userService.list(_) >> { throw new RuntimeException('db down') }
		0 * referenceData.bulkSave(_)
		0 * referenceData.bulkRemove(_)
		tenant.refType == 'Account'
		tenant.refId == '5'
		1 * integrationService.updateAccountIntegrationStatus(integration, AccountIntegration.Status.error,
			'NetBox inventory write failed: Tenant lookup failed: db down') >> Completable.complete()
		0 * integrationService.updateAccountIntegrationStatus(integration, AccountIntegration.Status.ok, _)
	}
}
