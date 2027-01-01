package io.github.muserooms.command

import android.content.Context
import io.github.muserooms.muse.protocol.Command
import io.github.muserooms.muse.protocol.LinkSession
import kotlinx.coroutines.CancellationException

/**
 * One optional feature module for Muse, with what it loads, its commands, its guide and what it forgets.
 */
internal interface Feature {
    /** The topic of muserooms.guide that explains it, or null when the commands say enough. */
    val topic: String? get() = null
    fun guide(): String = ""
    /** Reads what the feature keeps on the device; when the app starts. */
    fun load(context: Context) = Unit
    fun commands(scope: FeatureScope): List<Command>
    /** The owner is gone: deletes what was theirs. */
    suspend fun forgetOwner(context: Context)
}

/** Does every step, also when one before it fails; then throws the first failure. */
internal suspend fun forgetEach(vararg steps: suspend () -> Unit) {
    var failed: Exception? = null
    for (step in steps) {
        try {
            step()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (failed == null) failed = e
        }
    }
    failed?.let { throw it }
}

/** What the commands of one connection to Muse need from the app. */
internal class FeatureScope(
    val session: LinkSession,
    /** Throws unless the pairing the commands were registered for still holds. */
    val checkPaired: () -> Unit,
    val context: () -> Context?,
)

internal object Features {
    val all: List<Feature> = emptyList()

    val topics: List<String> get() = all.mapNotNull { it.topic }

    fun guide(topic: String): String? = all.find { it.topic == topic }?.guide()
}
