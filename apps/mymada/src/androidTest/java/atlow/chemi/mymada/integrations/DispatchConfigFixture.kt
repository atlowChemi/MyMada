package atlow.chemi.mymada.integrations

import org.junit.rules.ExternalResource

/** Synthetic local configuration only; never approves a server identity. */
class DispatchConfigFixture : ExternalResource() {
    private val original = DispatchConfiguration.readSnapshot
    override fun before() { DispatchConfiguration.readSnapshot = { DispatchSnapshot(phones, "\"fixture\"") } }
    override fun after() { DispatchConfiguration.readSnapshot = original }
    companion object {
        val phones = DispatchContract.regionKeys.mapIndexed { index, key ->
            key to "+1202555${(100 + index).toString().padStart(4, '0')}"
        }.toMap()
    }
}
