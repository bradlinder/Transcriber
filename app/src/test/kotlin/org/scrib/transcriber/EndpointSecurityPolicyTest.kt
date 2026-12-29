package org.scrib.transcriber

import org.junit.Assert.assertThrows
import org.junit.Test

class EndpointSecurityPolicyTest {

    @Test
    fun allowsHttpsEndpoints() {
        EndpointSecurityPolicy.validateEndpointUrl("https://api.openai.com/v1")
        EndpointSecurityPolicy.validateEndpointUrl("https://example.com:8443/v1")
    }

    @Test
    fun allowsCleartextHttpOnLocalAndPrivateNetworks() {
        val allowed = listOf(
            "http://localhost:8080/v1",
            "http://127.0.0.1:8080/v1",
            "http://192.168.1.50:8000/v1",
            "http://10.0.0.5/v1",
            "http://172.16.0.1/v1",
            "http://100.64.1.2/v1",
            "http://myserver.local:8080/v1",
            "http://[::1]:8080/v1",
            "http://[fd12:3456::1]:8080/v1"
        )
        for (url in allowed) {
            EndpointSecurityPolicy.validateEndpointUrl(url)
        }
    }

    @Test
    fun rejectsCleartextHttpOnPublicHostsAndInvalidSchemes() {
        val rejected = listOf(
            "http://api.openai.com/v1",
            "http://8.8.8.8/v1",
            "http://172.32.0.1/v1",
            "ftp://example.com/v1"
        )
        for (url in rejected) {
            assertThrows("Expected rejection for $url", IllegalArgumentException::class.java) {
                EndpointSecurityPolicy.validateEndpointUrl(url)
            }
        }
    }
}
