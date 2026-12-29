package org.scrib.transcriber

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalServicePolicyTest {

    @Test
    fun sameUidCallerIsAlwaysAllowed() {
        assertTrue(ExternalServicePolicy.isCallerAllowed(callingUid = 10042, myUid = 10042, externalAccessEnabled = false))
        assertTrue(ExternalServicePolicy.isCallerAllowed(callingUid = 10042, myUid = 10042, externalAccessEnabled = true))
    }

    @Test
    fun externalCallerIsDeniedByDefault() {
        assertFalse(ExternalServicePolicy.isCallerAllowed(callingUid = 10099, myUid = 10042, externalAccessEnabled = false))
    }

    @Test
    fun externalCallerIsAllowedWhenOptedIn() {
        assertTrue(ExternalServicePolicy.isCallerAllowed(callingUid = 10099, myUid = 10042, externalAccessEnabled = true))
    }
}
