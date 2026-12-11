package com.morpheusdata.netbox.inventory

import com.morpheusdata.model.AccountIntegration
import groovy.json.JsonOutput
import com.sun.net.httpserver.HttpServer
import spock.lang.Specification
import spock.lang.Unroll

class NetBoxInventorySourceConfigSpec extends Specification {

	HttpServer server
	String seenAuth

	def setup() {
		server = HttpServer.create(new InetSocketAddress('127.0.0.1', 0), 0)
		server.createContext('/api/status/') { ex ->
			seenAuth = ex.requestHeaders.getFirst('Authorization')
			ex.sendResponseHeaders(403, -1)
			ex.close()
		}
		server.start()
	}

	def cleanup() {
		server.stop(0)
	}

	String getBase() { "http://127.0.0.1:${server.address.port}".toString() }

	void "UI saved integration reads url and token from config cm.plugin"() {
		given:
		AccountIntegration integration = new AccountIntegration()
		integration.config = JsonOutput.toJson([cm: [plugin: [serviceUrl: base, serviceToken: 'ui-token']]])

		when:
		new NetBoxInventorySource().verify(integration)

		then:
		InventoryException e = thrown()
		e.messageArgs == ['403', '/api/status/']
		seenAuth == 'Token ui-token'
	}

	void "API saved integration still reads the domain fields"() {
		given:
		AccountIntegration integration = new AccountIntegration(serviceUrl: base, serviceToken: 'api-token')

		when:
		new NetBoxInventorySource().verify(integration)

		then:
		InventoryException e = thrown()
		e.messageArgs == ['403', '/api/status/']
		seenAuth == 'Token api-token'
	}

	@Unroll
	void "missing #missing fails with #key before any HTTP call"() {
		given:
		AccountIntegration integration = new AccountIntegration(serviceUrl: url == 'BASE' ? base : url, serviceToken: token)

		when:
		new NetBoxInventorySource().verify(integration)

		then:
		InventoryException e = thrown()
		e.messageKey == key
		seenAuth == null

		where:
		missing | url    | token | key
		'url'   | null   | 't'   | 'netbox.inventory.error.missingUrl'
		'url'   | '  '   | 't'   | 'netbox.inventory.error.missingUrl'
		'token' | 'BASE' | null  | 'netbox.inventory.error.missingToken'
		'token' | 'BASE' | ''    | 'netbox.inventory.error.missingToken'
	}
}
