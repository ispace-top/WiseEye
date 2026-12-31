package top.ispace.wiseeye.stream

/** 一段已完成的录像文件快照，用于计算清理策略。 */
data class RecordingFile(
    val path: String,
    val lastModifiedMs: Long,
    val sizeBytes: Long
)

/** 录像文件命名：WiseEye_yyyyMMdd_HHmmss[_n].mp4，只清理本应用生成的 MP4。 */
fun isRecordingFileName(name: String): Boolean =
    name.startsWith("WiseEye_") && name.endsWith(".mp4")

/**
 * 计算应删除的录像：先删除超过保留天数的文件，再在总大小超过上限时从最旧文件开始删除，
 * 直到满足空间上限。返回按时间从旧到新的删除列表。maxAgeDays / maxTotalBytes <= 0 视为不限制。
 */
fun selectRecordingsToDelete(
    files: List<RecordingFile>,
    nowMs: Long,
    maxAgeDays: Int,
    maxTotalBytes: Long
): List<RecordingFile> {
    val sorted = files.sortedWith(compareBy({ it.lastModifiedMs }, { it.path }))
    val deleted = mutableListOf<RecordingFile>()
    var remaining = sorted
    if (maxAgeDays > 0) {
        val cutoffMs = nowMs - maxAgeDays.toLong() * 86_400_000L
        val keep = mutableListOf<RecordingFile>()
        for (file in remaining) {
            if (file.lastModifiedMs < cutoffMs) deleted.add(file) else keep.add(file)
        }
        remaining = keep
    }
    if (maxTotalBytes > 0) {
        var total = remaining.sumOf { it.sizeBytes }
        var index = 0
        while (total > maxTotalBytes && index < remaining.size) {
            val victim = remaining[index++]
            deleted.add(victim)
            total -= victim.sizeBytes
        }
    }
    return deleted
}
