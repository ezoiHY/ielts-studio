import AppKit
import Foundation
import SwiftUI

enum SidebarItem: String, Hashable, CaseIterable, Identifiable {
    case today, listening, reading, writing, speaking, mock, dictation, vocab, wrongBook, stats, coach, sync, phone
    var id: String { rawValue }
    var title: String {
        switch self {
        case .today: return "今日"
        case .listening: return "听力"
        case .reading: return "阅读"
        case .writing: return "写作"
        case .speaking: return "口语"
        case .mock: return "模考"
        case .dictation: return "逐句听写"
        case .vocab: return "单词本"
        case .wrongBook: return "错题本"
        case .coach: return "弱项提升"
        case .stats: return "统计"
        case .sync: return "题库同步"
        case .phone: return "手机同步"
        }
    }
    var symbol: String {
        switch self {
        case .today: return "sun.horizon"
        case .listening: return "headphones"
        case .reading: return "book.pages"
        case .writing: return "pencil.and.scribble"
        case .speaking: return "mic"
        case .mock: return "stopwatch"
        case .dictation: return "waveform.and.mic"
        case .vocab: return "character.book.closed"
        case .wrongBook: return "arrow.triangle.2.circlepath"
        case .coach: return "scope"
        case .stats: return "chart.bar.xaxis"
        case .sync: return "arrow.down.circle"
        case .phone: return "iphone"
        }
    }
}

/// 全局状态：题库、学习记录、同步。
@Observable
final class AppModel {
    let bank = BankStore()
    let study = StudyStore()
    let sync = SyncService()
    let account = AccountService()

    var selection: SidebarItem? = .today
    /// 任何学习记录变化后自增，视图据此刷新
    var revision = 0
    var bankRevision = 0

    var openRetestUnits = Set<String>()
    var progress: [String: UnitProgress] = [:]
    var dueCount = 0
    /// 单词本里今天到期的词
    var vocabDue = 0

    init() {
        Paths.ensure()
        // 启动参数 -startScreen listening 之类，直接打开对应页面（不写入偏好设置）
        if let s = UserDefaults.standard.volatileDomain(forName: UserDefaults.argumentDomain)["startScreen"] as? String,
           let item = SidebarItem(rawValue: s) {
            selection = item
        }
        refresh()
        account.refresh()
        // 同步引擎随 App 打包：装到数据文件夹，并按设置装好每天的定时任务
        DispatchQueue.global(qos: .utility).async { SyncInstaller.ensure() }
        // 预先取登录 shell 的 PATH，复盘侧边栏第一次调用 Claude CLI 时不卡界面
        DispatchQueue.global(qos: .utility).async { _ = ClaudeCLI.shellPath }
        // 学习记录每天备份一次：启动时和切回 App 时检查
        Backup.runIfNeeded()
        NotificationCenter.default.addObserver(forName: NSApplication.didBecomeActiveNotification, object: nil, queue: .main) { _ in
            Backup.runIfNeeded()
        }
        sync.onFinish = { [weak self] in
            self?.bank.reopen()
            self?.bankRevision += 1
        }
        sync.startPolling(bank: bank) { [weak self] changed in
            if changed { self?.bankRevision += 1 }
        }
    }

    /// 最近一次收词，做题窗口据此弹出提示
    var lastVocab: VocabAdded?

    func refresh() {
        progress = study.progress()
        dueCount = study.dueCards().count
        vocabDue = study.vocabDueCount()
        revision += 1
    }

    /// 把选中的词加入单词本：查离线词典、取原形、记下出处
    @discardableResult
    func captureVocab(_ c: VocabCapture, scope: String = "", announce: Bool = true) -> VocabAdded? {
        guard let r = Lexicon.resolve(c.text, sentence: c.sentence) else { return nil }
        var brief = r.entry?.brief
        if (brief ?? "").isEmpty, r.key.contains(" "), let ex = Lexicon.phraseGloss(r.word) {
            brief = ex.zh
        }
        let res = study.addVocab(key: r.key, word: r.word, entry: r.entry, brief: brief, capture: c)
        let added = VocabAdded(key: r.key, word: r.word, phonetic: r.entry?.phonetic, brief: brief,
                               isNew: res.isNew, sourceId: res.sourceId, scope: scope)
        if announce { lastVocab = added }
        vocabDue = study.vocabDueCount()
        revision += 1
        return added
    }

    func undoVocab(_ a: VocabAdded) {
        study.undoVocab(key: a.key, sourceId: a.sourceId, wasNew: a.isNew)
        if lastVocab?.id == a.id { lastVocab = nil }
        vocabDue = study.vocabDueCount()
        revision += 1
    }
}

extension Color {
    static func channel(_ c: String) -> Color {
        switch c {
        case "listening": return Color(red: 0.16, green: 0.62, blue: 0.78)
        case "reading": return Color(red: 0.42, green: 0.36, blue: 0.86)
        case "writing": return Color(red: 0.93, green: 0.52, blue: 0.24)
        default: return .accentColor
        }
    }
    static let correct = Color(red: 0.18, green: 0.68, blue: 0.42)
    static let wrong = Color(red: 0.90, green: 0.30, blue: 0.36)

    init?(hex: String?) {
        guard var h = hex?.trimmingCharacters(in: .whitespaces), h.hasPrefix("#") else { return nil }
        h.removeFirst()
        guard h.count == 6, let v = Int(h, radix: 16) else { return nil }
        self.init(red: Double((v >> 16) & 0xff) / 255, green: Double((v >> 8) & 0xff) / 255, blue: Double(v & 0xff) / 255)
    }
}
