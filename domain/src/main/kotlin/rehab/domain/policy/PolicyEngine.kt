package rehab.domain.policy

import rehab.domain.model.BlockReason
import rehab.domain.model.Decision
import rehab.domain.ports.DevOverrides
import rehab.domain.ports.SettingsRepo
import rehab.domain.ports.UsageLog
import java.time.Instant

class PolicyEngine(
    private val settings: SettingsRepo,
    private val schedule: Schedule,
    private val quota: SlidingQuota,
    private val unlock: UnlockPolicy,
    private val usage: UsageLog,
    private val overrides: () -> DevOverrides = { DevOverrides.NONE },
) {
    fun evaluate(now: Instant): Decision {
        val o = overrides()
        // Session de test : la suspension l'emporte sur tout, conditions forcées comprises.
        if (o.suspended) return Decision.Allow
        if (unlock.activeUnlockUntil(now) != null) return Decision.Allow
        schedule.activeNight(now)?.let { return Decision.Block(BlockReason.Night, it.end) }
        if (o.forceNight) return Decision.Block(BlockReason.Night, now.plus(DevOverrides.FORCED_NIGHT_LENGTH))
        quotaStatus(now).unlockAt?.let { return Decision.Block(BlockReason.Quota, it) }
        if (o.forceQuota) return Decision.Block(BlockReason.Quota, now.plus(DevOverrides.FORCED_QUOTA_LENGTH))
        return Decision.Allow
    }

    fun quotaStatus(now: Instant): SlidingQuota.Result {
        val windows = settings.get().quotaWindows
        val longest = windows.maxOfOrNull { it.duration } ?: return SlidingQuota.Result(emptyList(), null)
        return quota.evaluate(windows, usage.intervalsSince(now.minus(longest)), now)
    }
}
