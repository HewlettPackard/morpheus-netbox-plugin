package com.morpheusdata.netbox.inventory

import com.morpheusdata.core.MorpheusContext
import com.morpheusdata.core.data.DataQuery
import com.morpheusdata.model.Account
import com.morpheusdata.model.ComputeSite
import com.morpheusdata.model.ReferenceData
import groovy.json.JsonOutput
import groovy.util.logging.Slf4j

/**
 * Writes an InventorySnapshot into account scoped ReferenceData (categories aif.netbox.*) and ComputeSite rows.
 */
@Slf4j
class InventoryWriter {

	static final String CATEGORY_PREFIX = 'aif.netbox.'
	// listByAccountIdAndCategoryMatch is a SQL like; readers need the trailing %
	static final String CATEGORY_MATCH = CATEGORY_PREFIX + '%'
	static final String SITE_CODE_PREFIX = 'aif.netbox.site.'
	static final List<String> KINDS = ['tenant', 'rack', 'cluster', 'node']
	// ReferenceData type, keyValue and value are not nullable and blank binds to null
	static final String NONE = '_none'
	static final String DEFAULT_TYPE = 'string'
	static final long USER_PAGE_SIZE = 500
	static final int SERVER_NAME_BATCH = 500
	static final String LINKED = 'linked'
	static final String NO_TENANT = 'noTenant'
	static final String TENANT_UNMATCHED = 'tenantUnmatched'
	static final String NO_SERVER = 'noServer'
	static final String AMBIGUOUS = 'ambiguous'

	MorpheusContext morpheus
	// node externalId -> [status, serverId]
	Map<String, List> serverLinks = [:]

	InventoryWriter(MorpheusContext morpheus) {
		this.morpheus = morpheus
	}

	void write(Account account, InventorySnapshot snapshot) {
		Map<String, List<ReferenceData>> existingByKind = [:]
		for(String kind in KINDS) {
			existingByKind[kind] = morpheus.services.referenceData.list(new DataQuery().withFilter('account.id', account.id).withFilter('category', CATEGORY_PREFIX + kind))
			guardEmpty(CATEGORY_PREFIX + kind, snapshot.byKind(kind), existingByKind[kind])
		}
		List<ComputeSite> existingSites = morpheus.services.computeSite.list(new DataQuery().withFilter('account.id', account.id))
			.findAll { it.code?.startsWith(SITE_CODE_PREFIX) }
		guardEmpty(SITE_CODE_PREFIX, snapshot.sites, existingSites)
		Map<String, Account> accountsByKey = loadAccountsByNameOrSubdomain()
		serverLinks = resolveServerLinks(snapshot.byKind('node'), accountsByKey)
		for(String kind in KINDS) {
			syncCategory(account.id, kind, snapshot.byKind(kind), existingByKind[kind], accountsByKey)
		}
		syncSites(account, snapshot.sites, existingSites)
	}

	// an empty answer next to existing rows is more likely a NetBox fault than a real wipe; keep the rows
	protected static void guardEmpty(String category, List items, List existing) {
		if(!items && existing) {
			throw new InventoryException(InventoryErrors.EMPTY, [category, existing.size().toString()])
		}
	}

	protected void syncCategory(Long accountId, String kind, List<InventoryRecord> items, List<ReferenceData> existing, Map<String, Account> accountsByKey) {
		String category = CATEGORY_PREFIX + kind
		Map<String, ReferenceData> byExternalId = existing.collectEntries { [(it.externalId): it] }
		List<ReferenceData> adds = []
		List<ReferenceData> updates = []
		for(InventoryRecord item in items) {
			ReferenceData row = byExternalId.remove(item.externalId)
			if(row) {
				List before = snapshotOf(row)
				apply(item, row, accountsByKey)
				if(before != snapshotOf(row)) {
					updates << row
				}
			} else {
				row = new ReferenceData(account: new Account(id: accountId), category: category, externalId: item.externalId,
					code: "${category}.${item.externalId}".toString())
				apply(item, row, accountsByKey)
				adds << row
			}
		}
		if(adds) {
			def res = morpheus.services.referenceData.bulkCreate(adds)
			if(!res.success) throw new InventoryException(InventoryErrors.BULK, [category, 'create', res.msg?.toString()])
		}
		if(updates) {
			def res = morpheus.services.referenceData.bulkSave(updates)
			if(!res.success) throw new InventoryException(InventoryErrors.BULK, [category, 'save', res.msg?.toString()])
		}
		if(byExternalId) {
			def res = morpheus.services.referenceData.bulkRemove(byExternalId.values() as List)
			if(!res.success) throw new InventoryException(InventoryErrors.BULK, [category, 'remove', res.msg?.toString()])
		}
		log.info("NetBox inventory ${category}: added ${adds.size()} updated ${updates.size()} removed ${byExternalId.size()}")
	}

	protected void apply(InventoryRecord item, ReferenceData row, Map<String, Account> accountsByKey) {
		row.name = item.name
		row.keyValue = item.keyValue
		row.value = item.value
		row.typeValue = item.typeValue
		row.xRef = item.xRef
		row.flagValue = item.flagValue
		row.numberValue = item.numberValue
		List link = item.serverName ? serverLinks[item.externalId] : null
		Map raw = link ? (item.rawData ?: [:]) + [linkStatus: link[0]] : item.rawData
		row.rawData = raw != null ? JsonOutput.toJson(raw) : null
		row.refType = null
		row.refId = null
		if(item.accountMatchKeys) {
			Account match = item.accountMatchKeys.findResult { accountsByKey[it.toLowerCase()] }
			if(match) {
				row.refType = 'Account'
				row.refId = match.id.toString()
			}
		}
		if(link && link[1]) {
			row.refType = 'ComputeServer'
			row.refId = link[1].toString()
		}
		normalize(row)
	}

	protected void syncSites(Account account, List<InventorySite> sites, List<ComputeSite> existing) {
		Map<String, ComputeSite> byCode = existing.collectEntries { [(it.code): it] }
		for(InventorySite s in sites) {
			String code = SITE_CODE_PREFIX + s.externalId
			ComputeSite site = byCode.remove(code)
			if(site) {
				if(site.name != s.name || site.location != s.location) {
					site.name = s.name
					site.location = s.location
					if(!morpheus.services.computeSite.save(site)) throw new InventoryException(InventoryErrors.BULK, [SITE_CODE_PREFIX, 'save', code])
				}
			} else {
				if(!morpheus.services.computeSite.create(new ComputeSite(account: account, code: code, name: s.name, location: s.location))) {
					throw new InventoryException(InventoryErrors.BULK, [SITE_CODE_PREFIX, 'create', code])
				}
			}
		}
		for(ComputeSite gone in byCode.values()) {
			if(!morpheus.services.computeSite.remove(gone)) throw new InventoryException(InventoryErrors.BULK, [SITE_CODE_PREFIX, 'remove', gone.code])
		}
	}

	// plugin-api 1.7 has no account data service; derive accounts from users, paged (MORPH-22204).
	// A lookup failure propagates so refresh fails and existing tenant links stay.
	protected Map<String, Account> loadAccountsByNameOrSubdomain() {
		Map<String, Account> rtn = [:]
		long offset = 0
		while(true) {
			DataQuery query = new DataQuery()
			query.max = USER_PAGE_SIZE
			query.offset = offset
			List users
			try {
				users = morpheus.services.admin.user.list(query) ?: []
			} catch(Exception e) {
				throw new InventoryException(InventoryErrors.ACCOUNT_LOOKUP, [InventoryErrors.describe(e)])
			}
			for(def u in users) {
				Account a = u.account
				if(a?.name) rtn[a.name.toLowerCase()] = a
				if(a?.subdomain) rtn[a.subdomain.toLowerCase()] = a
			}
			if(users.size() < USER_PAGE_SIZE) break
			offset += USER_PAGE_SIZE
		}
		return rtn
	}

	// a node links only to a server in the account matched to its NetBox tenant; one name query per account
	protected Map<String, List> resolveServerLinks(List<InventoryRecord> nodes, Map<String, Account> accountsByKey) {
		Map<String, List> rtn = [:]
		Map<Long, List<InventoryRecord>> nodesByAccount = [:]
		for(InventoryRecord n in nodes) {
			if(!n.serverName) continue
			if(!n.tenantMatchKeys) {
				rtn[n.externalId] = [NO_TENANT, null]
				continue
			}
			Account match = n.tenantMatchKeys.findResult { accountsByKey[it.toLowerCase()] }
			if(!match) {
				rtn[n.externalId] = [TENANT_UNMATCHED, null]
				continue
			}
			nodesByAccount.computeIfAbsent(match.id) { [] } << n
		}
		nodesByAccount.each { Long accountId, List<InventoryRecord> accountNodes ->
			Map<String, List<Long>> idsByName = loadServerIdsByName(accountId, accountNodes*.serverName.unique() as List<String>)
			for(InventoryRecord n in accountNodes) {
				List<Long> ids = idsByName[n.serverName] ?: []
				rtn[n.externalId] = ids.size() == 1 ? [LINKED, ids[0]] : [ids ? AMBIGUOUS : NO_SERVER, null]
			}
		}
		return rtn
	}

	protected Map<String, List<Long>> loadServerIdsByName(Long accountId, List<String> names) {
		Map<String, List<Long>> idsByName = [:]
		for(List<String> batch in names.collate(SERVER_NAME_BATCH)) {
			for(def server in morpheus.services.computeServer.list(new DataQuery().withFilter('account.id', accountId).withFilter('name', 'in', batch))) {
				idsByName.computeIfAbsent(server.name) { [] } << server.id
			}
		}
		return idsByName
	}

	protected static void normalize(ReferenceData r) {
		r.type = r.type ?: DEFAULT_TYPE
		r.keyValue = r.keyValue ?: NONE
		r.value = r.value ?: NONE
	}

	protected static List snapshotOf(ReferenceData r) {
		[r.name, r.keyValue, r.value, r.typeValue, r.xRef, r.flagValue, r.numberValue, r.refType, r.refId, r.rawData]
	}
}
