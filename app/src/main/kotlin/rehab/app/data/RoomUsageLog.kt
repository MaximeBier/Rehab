package rehab.app.data

import rehab.app.data.db.UsageIntervalDao
import rehab.app.data.db.UsageIntervalEntity
import rehab.domain.model.TargetId
import rehab.domain.model.UsageInterval
import rehab.domain.ports.UsageLog
import java.time.Instant

class RoomUsageLog(private val dao: UsageIntervalDao, private val marker: TestMarker = TestMarker.NEVER) : UsageLog {
    override fun intervalsSince(from: Instant) = dao.since(from.toEpochMilli()).map { it.toDomain() }
    override fun openInterval() = dao.open()?.toDomain()
    override fun open(target: TargetId, start: Instant): UsageInterval {
        val id = dao.insert(UsageIntervalEntity(targetId = target.value, startUtc = start.toEpochMilli(), endUtc = start.toEpochMilli(), open = true, test = marker.isTest()))
        return UsageInterval(id, target, start, start, open = true)
    }
    // Mise à jour ciblée : la colonne `test` d'une ligne ne change jamais après son écriture.
    override fun update(interval: UsageInterval) =
        dao.updateInterval(interval.id, interval.target.value, interval.start.toEpochMilli(), interval.end.toEpochMilli(), interval.open)
    override fun delete(id: Long) = dao.delete(id)
    override fun purgeBefore(instant: Instant) = dao.purgeBefore(instant.toEpochMilli())
    /** Intervalle déjà fermé (usage fictif du mode développeur), marqué comme toute ligne écrite pendant une session. */
    fun insertClosed(target: TargetId, start: Instant, end: Instant, test: Boolean = marker.isTest()): Long =
        dao.insert(UsageIntervalEntity(targetId = target.value, startUtc = start.toEpochMilli(), endUtc = end.toEpochMilli(), open = false, test = test))

    fun latest(limit: Int) = dao.latest(limit).map { it.toDomain() }

    /** Identifiants des intervalles écrits pendant une session de test (Journal). */
    fun testIds(): Set<Long> = dao.testIds().toSet()
    fun countTest(): Int = dao.countTest()
    fun deleteTest() = dao.deleteTest()

    private fun UsageIntervalEntity.toDomain() =
        UsageInterval(id, TargetId(targetId), Instant.ofEpochMilli(startUtc), Instant.ofEpochMilli(endUtc), open)
}
