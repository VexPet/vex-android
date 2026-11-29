package app.vex.pet

/** Status of the optional on-device model (Gemini Nano in the play build; never present in the foss build). */
enum class DeviceState { UNKNOWN, AVAILABLE, DOWNLOADABLE, DOWNLOADING, UNAVAILABLE }

/** The local brain slot. Each build flavor supplies its own (see Flavor.deviceBrain). */
interface DeviceBrain : Brain {
    val state: DeviceState
    suspend fun refresh(): DeviceState
    suspend fun download(onDone: (Boolean) -> Unit)
}

/** foss (and fallback) local brain: just the rule-based offline brain, nothing to download. */
class OfflineDeviceBrain(private val fallback: Brain) : DeviceBrain {
    override val state = DeviceState.UNAVAILABLE
    override val label: String get() = fallback.label
    override val lastSource: String get() = fallback.lastSource
    override suspend fun refresh() = DeviceState.UNAVAILABLE
    override suspend fun download(onDone: (Boolean) -> Unit) = onDone(false)
    override suspend fun reply(userText: String, ctx: BrainContext): String = fallback.reply(userText, ctx)
}
