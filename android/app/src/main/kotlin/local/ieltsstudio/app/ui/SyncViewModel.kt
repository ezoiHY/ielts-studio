package local.ieltsstudio.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import local.ieltsstudio.app.AppGraph
import local.ieltsstudio.app.Settings
import local.ieltsstudio.core.Days
import local.ieltsstudio.core.Epoch
import local.ieltsstudio.core.now
import local.ieltsstudio.core.sync.Incoming
import local.ieltsstudio.core.sync.MergeReport
import local.ieltsstudio.core.sync.SyncClient
import local.ieltsstudio.core.sync.SyncException
import local.ieltsstudio.core.sync.SyncFiles
import local.ieltsstudio.core.sync.SyncTarget
import java.io.File

/**
 * One sync with the Mac: find it, upload a copy of study.db, let the Mac merge both sides,
 * check the merged copy and put it in place of the phone's database.
 */
class SyncViewModel(private val graph: AppGraph) : ViewModel() {
    enum class Step(val label: String) {
        Connect("连接 Mac"),
        Upload("上传手机上的记录"),
        Merge("Mac 合并两边的记录"),
        Save("保存合并结果"),
    }

    sealed interface Phase {
        data object Ready : Phase
        data class Working(val step: Step, val progress: Float? = null) : Phase
        data class Done(val outcome: Outcome) : Phase
        data class Failed(val message: String, val retryable: Boolean) : Phase
    }

    data class Outcome(
        val mac: String,
        /** What the Mac took from the phone. */
        val sent: MergeReport,
        /** What the phone got from the Mac. */
        val received: Incoming,
        /** The Mac's exam date, while it differs from the phone's. */
        val macExam: Epoch? = null,
        /** The phone now uses this exam date from the Mac. */
        val examAdopted: Epoch? = null,
        /** The phone had a date of its own, and the learner chose the Mac's instead. */
        val examReplaced: Boolean = false,
    )

    var phase: Phase by mutableStateOf(Phase.Ready)
        private set
    var macName: String? by mutableStateOf(null)
        private set

    // The pairing form, kept across attempts.
    var manual: Boolean by mutableStateOf(false)
    var address: String by mutableStateOf(graph.settings.syncAddress)
    var code: String by mutableStateOf("")
    private var target: SyncTarget? = null

    fun start(target: SyncTarget) {
        if (phase is Phase.Working) return
        this.target = target
        macName = target.name
        phase = Phase.Working(Step.Connect)
        viewModelScope.launch {
            phase = try {
                finish(target, withContext(Dispatchers.IO) { run(target) })
            } catch (e: SyncException) {
                // A wrong or expired code has to be typed again.
                if (!e.retryable) code = ""
                Phase.Failed(e.message ?: "同步没有完成。", e.retryable)
            } catch (e: Exception) {
                Phase.Failed("同步没有完成：${e.message ?: e.javaClass.simpleName}", retryable = true)
            }
        }
    }

    fun retry() {
        target?.let(::start)
    }

    /** Back to the pairing form, opened on what was used last. */
    fun edit() {
        if (phase is Phase.Working) return
        if (manual) address = target?.address() ?: address
        phase = Phase.Ready
    }

    /** Back to pairing, for the next sync. */
    fun reset() {
        if (phase !is Phase.Working) phase = Phase.Ready
    }

    fun useMacExamDate() {
        val done = phase as? Phase.Done ?: return
        val exam = done.outcome.macExam ?: return
        graph.settings.updateExamDate(exam)
        phase = done.copy(outcome = done.outcome.copy(macExam = null, examAdopted = exam, examReplaced = true))
    }

    fun keepPhoneExamDate() {
        val done = phase as? Phase.Done ?: return
        phase = done.copy(outcome = done.outcome.copy(macExam = null))
    }

    private class Result(val host: String, val mac: String, val sent: MergeReport, val received: Incoming, val examDate: Long?)

    /** Runs off the main thread. Compose state may be written from any thread. */
    private fun run(target: SyncTarget): Result {
        val client = SyncClient(target, graph.deviceName)
        val hello = client.hello()
        macName = hello.name
        val folder = graph.syncFolder.apply { deleteRecursively(); mkdirs() }
        try {
            val upload = File(folder, "phone.db")
            val snapshot = File(folder, "mac.db")
            SyncFiles.export(graph.store.db, upload)
            phase = Phase.Working(Step.Upload, 0f)
            var shown = -1
            val reply = client.sync(hello.host, upload, snapshot, graph.settings.examDate?.toLong()) { sent ->
                val percent = (sent * 100).toInt()
                if (percent != shown) {
                    shown = percent
                    phase = if (sent < 1f) Phase.Working(Step.Upload, sent) else Phase.Working(Step.Merge)
                }
            }
            phase = Phase.Working(Step.Save)
            val received = SyncFiles.adopt(BundledSQLiteDriver(), snapshot, upload)
            graph.replaceDatabase(snapshot)
            return Result(hello.host, reply.macName ?: hello.name, reply.report, received, reply.examDate)
        } finally {
            folder.deleteRecursively()
        }
    }

    private fun finish(target: SyncTarget, result: Result): Phase {
        val settings = graph.settings
        val mine = settings.examDate
        val mac = result.examDate?.toDouble()?.let(Days::startOfDay)
        var outcome = Outcome(result.mac, result.sent, result.received)
        if (mac != null && mine == null) {
            settings.updateExamDate(mac)
            outcome = outcome.copy(examAdopted = mac)
        } else if (mac != null && mine != null && Days.startOfDay(mine) != mac) {
            outcome = outcome.copy(macExam = mac)
        }
        settings.recordSync(Settings.LastSync(now(), result.mac, summary(outcome)), target.address(result.host))
        address = settings.syncAddress
        code = ""
        return Phase.Done(outcome)
    }

    companion object {
        /** Like the Mac's PhoneSync.Report.summary: plans and cached sentences ride along unmentioned. */
        fun describe(report: MergeReport): String = listOfNotNull(
            "复习 ${report.reviews} 条".takeIf { report.reviews > 0 },
            "作答 ${report.steps} 步".takeIf { report.steps > 0 },
            "完成 ${report.rounds} 轮".takeIf { report.rounds > 0 },
        ).joinToString("、").ifEmpty { "没有新记录" }

        fun describe(incoming: Incoming): String = listOfNotNull(
            "复习 ${incoming.reviews} 条".takeIf { incoming.reviews > 0 },
            "完成 ${incoming.rounds} 轮".takeIf { incoming.rounds > 0 },
        ).joinToString("、").ifEmpty { "没有新记录" }

        private fun summary(outcome: Outcome): String =
            if (describe(outcome.sent) == "没有新记录" && outcome.received.isEmpty) "两边的记录已经一致"
            else "手机 → Mac：${describe(outcome.sent)}；Mac → 手机：${describe(outcome.received)}"
    }
}
