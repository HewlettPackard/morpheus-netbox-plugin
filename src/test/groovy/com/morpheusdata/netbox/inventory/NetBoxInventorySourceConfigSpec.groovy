package com.morpheusdata.netbox.inventory

import com.morpheusdata.model.AccountIntegration
import groovy.json.JsonOutput
import com.sun.net.httpserver.HttpServer
import spock.lang.Specification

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
}
