package app.splitevenly.platform

import java.io.File
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

/** Export CSV closed the app: its authority was the literal text of a template, which no provider has. */
class FileProviderAuthorityTest {
    @Test
    fun authorityIsTheRealPackageName() {
        assertEquals("app.splitevenly.fileprovider", fileProviderAuthority("app.splitevenly"))
    }

    @Test
    fun manifestDeclaresTheSameAuthority() {
        val manifest = File("../androidApp/src/main/AndroidManifest.xml").readText()
        assertContains(manifest, "android:authorities=\"${fileProviderAuthority("\${applicationId}")}\"")
    }
}
