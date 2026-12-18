import Foundation

/// 手机同步：把安卓版上传的 study.db 合并进 Mac 的学习记录，再把合并后的快照交回手机。
/// 每次都是整库合并，重复同步不会重复写入。未完成的一轮留在开始它的那台设备上。
enum PhoneSync {
    /// The phone sends its version with every request. Raise it when the phone starts
    /// writing a table the merge below does not cover, so an older Mac refuses instead of
    /// silently dropping that table when the phone replaces its database with the snapshot.
    static let protocolVersion = 1
    /// Tables the phone writes. Anything else on the phone is a copy of an earlier snapshot.
    static let phoneTables = ["word_plans", "word_reviews", "word_rounds", "word_steps", "word_skill_steps", "word_sentences"]

    struct Report: Codable, Equatable {
        var reviews = 0
        var steps = 0
        var rounds = 0
        var plans = 0
        var sentences = 0
        /// Words whose FSRS chain was recomputed because new events arrived.
        var replayed = 0

        var isEmpty: Bool { reviews + steps + rounds + plans + sentences == 0 }
        var header: String {
            "reviews=\(reviews);steps=\(steps);rounds=\(rounds);plans=\(plans);sentences=\(sentences);replayed=\(replayed)"
        }
        var summary: String {
            if isEmpty { return "手机上没有新的学习记录" }
            var parts = ["复习 \(reviews) 条", "作答 \(steps) 步", "完成 \(rounds) 轮"]
            if sentences > 0 { parts.append("例句 \(sentences) 句") }
            return "合并了 " + parts.joined(separator: " · ")
        }
    }

    enum Failure: LocalizedError {
        case invalid(String)
        var errorDescription: String? {
            switch self { case .invalid(let message): return message }
        }
    }

    // MARK: 合并

    /// Merge the phone's database into the Mac's in one transaction.
    @discardableResult
    static func merge(phone: URL, into studyPath: String) throws -> Report {
        guard let head = try? FileHandle(forReadingFrom: phone).read(upToCount: 16),
              head == Data("SQLite format 3\0".utf8) else {
            throw Failure.invalid("手机上传的不是数据库文件，请在手机上重试。")
        }
        let db = try SQLiteDB(path: studyPath)
        try db.execute("ATTACH DATABASE ? AS phone", [phone.path])
        defer { _ = try? db.execute("DETACH DATABASE phone") }
        try validate(db)
        try db.execute("BEGIN IMMEDIATE")
        do {
            var report = Report()
            // A day's plan is frozen once it exists. Keep the Mac's when both made one.
            report.plans = try db.execute("INSERT OR IGNORE INTO main.word_plans(day,plan) SELECT day,plan FROM phone.word_plans")
            report.sentences = try mergeSentences(db)
            report.steps = try mergeSteps(db)
            try db.execute("""
                INSERT OR IGNORE INTO main.word_skill_steps(round_id,step,exercise,skill)
                SELECT round_id,step,exercise,skill FROM phone.word_skill_steps
                """)
            report.rounds = try mergeRounds(db)
            (report.reviews, report.replayed) = try mergeReviews(db)
            try db.execute("COMMIT")
            return report
        } catch {
            _ = try? db.execute("ROLLBACK")
            throw error
        }
    }

    private static func validate(_ db: SQLiteDB) throws {
        let check: String? = db.scalar("PRAGMA phone.quick_check")
        guard check == "ok" else { throw Failure.invalid("手机上传的数据库已损坏，请在手机上重试。") }
        let names = Set(try db.query("SELECT name FROM phone.sqlite_master WHERE type='table'").compactMap { $0.string("name") })
        let missing = phoneTables.filter { !names.contains($0) }
        guard missing.isEmpty else {
            throw Failure.invalid("手机上传的不是 IELTS Studio 的学习记录（缺少 \(missing.joined(separator: "、"))）。")
        }
    }

    private static func mergeSentences(_ db: SQLiteDB) throws -> Int {
        let added = try db.execute("""
            INSERT OR IGNORE INTO main.word_sentences(fingerprint,word,sentence,answer,translation,source,used)
            SELECT fingerprint,word,sentence,answer,translation,source,used FROM phone.word_sentences
            """)
        // A sentence answered on either device is used up on both.
        try db.execute("""
            UPDATE main.word_sentences SET used=(SELECT MIN(p.used) FROM phone.word_sentences p
              WHERE p.fingerprint=main.word_sentences.fingerprint)
            WHERE used IS NULL AND fingerprint IN (SELECT fingerprint FROM phone.word_sentences WHERE used IS NOT NULL)
            """)
        return added
    }

    /// Several queries read word_steps in rowid order (pending supplements, mastery ties),
    /// so the merged table is rewritten in time order instead of appending the phone's steps.
    private static func mergeSteps(_ db: SQLiteDB) throws -> Int {
        let added: Int = db.scalar("""
            SELECT count(*) FROM phone.word_steps p
            WHERE NOT EXISTS (SELECT 1 FROM main.word_steps m WHERE m.round_id=p.round_id AND m.step=p.step)
            """) ?? 0
        guard added > 0 else { return 0 }
        try db.executeScript("""
            CREATE TEMP TABLE sync_steps AS
              SELECT round_id,step,word,phase,at,seconds,grade FROM main.word_steps
              UNION ALL
              SELECT round_id,step,word,phase,at,seconds,grade FROM phone.word_steps p
              WHERE NOT EXISTS (SELECT 1 FROM main.word_steps m WHERE m.round_id=p.round_id AND m.step=p.step);
            DELETE FROM main.word_steps;
            INSERT INTO main.word_steps(round_id,step,word,phase,at,seconds,grade)
              SELECT round_id,step,word,phase,at,seconds,grade FROM sync_steps ORDER BY at,round_id,step;
            DROP TABLE sync_steps;
            """)
        return added
    }

    /// The newest row is "the previous round", so finished rounds are rewritten in the order
    /// they finished, and the Mac's unfinished round stays last. The phone's unfinished round
    /// never leaves the phone.
    private static func mergeRounds(_ db: SQLiteDB) throws -> Int {
        let added: Int = db.scalar("""
            SELECT count(*) FROM phone.word_rounds p
            WHERE p.finished IS NOT NULL AND NOT EXISTS (SELECT 1 FROM main.word_rounds m WHERE m.id=p.id)
            """) ?? 0
        guard added > 0 else { return 0 }
        try db.executeScript("""
            CREATE TEMP TABLE sync_rounds AS
              SELECT id,version,finished,state FROM main.word_rounds WHERE finished IS NOT NULL
              UNION ALL
              SELECT id,version,finished,state FROM phone.word_rounds p
              WHERE p.finished IS NOT NULL AND NOT EXISTS (SELECT 1 FROM main.word_rounds m WHERE m.id=p.id);
            CREATE TEMP TABLE sync_active AS SELECT id,version,finished,state FROM main.word_rounds WHERE finished IS NULL;
            DELETE FROM main.word_rounds;
            INSERT INTO main.word_rounds(id,version,finished,state)
              SELECT id,version,finished,state FROM sync_rounds ORDER BY finished,id;
            INSERT INTO main.word_rounds(id,version,finished,state) SELECT id,version,finished,state FROM sync_active;
            DROP TABLE sync_rounds;
            DROP TABLE sync_active;
            """)
        return added
    }

    private struct Event {
        var at: Double
        var grade: Int
        var mode: String
        var seconds: Double

        init?(_ row: SQLiteDB.Row) {
            guard let at = row.double("at"), let grade = row.int("grade") else { return nil }
            self.at = at
            self.grade = grade
            mode = row.string("mode") ?? VocabReviewMode.recall.rawValue
            seconds = row.double("seconds") ?? 0
        }
    }

    /// Each review row stores the FSRS state it produced, and the latest state is the row
    /// with the highest id. For every word with new events, keep the history before the first
    /// new event as recorded, then replay everything after it in time order.
    private static func mergeReviews(_ db: SQLiteDB) throws -> (added: Int, replayed: Int) {
        let incoming = try db.query("""
            SELECT word,at,grade,mode,seconds FROM phone.word_reviews p
            WHERE NOT EXISTS (SELECT 1 FROM main.word_reviews m WHERE m.word=p.word AND m.at=p.at)
            """)
        var byWord = [String: [Event]]()
        for row in incoming {
            guard let word = row.string("word"), let event = Event(row), VocabGrade(rawValue: event.grade) != nil else { continue }
            byWord[word, default: []].append(event)
        }
        var added = 0
        for (word, events) in byWord.sorted(by: { $0.key < $1.key }) {
            guard let first = events.map(\.at).min() else { continue }
            var previous = try db.query("""
                SELECT at,stability,difficulty,due FROM main.word_reviews WHERE word=? AND at<?
                ORDER BY at DESC,id DESC LIMIT 1
                """, [word, first]).first.flatMap(memory)
            let later = try db.query("SELECT at,grade,mode,seconds FROM main.word_reviews WHERE word=? AND at>=?", [word, first])
                .compactMap(Event.init)
            try db.execute("DELETE FROM main.word_reviews WHERE word=? AND at>=?", [word, first])
            for event in (later + events).sorted(by: { $0.at < $1.at }) {
                guard let grade = VocabGrade(rawValue: event.grade) else { continue }
                let next = WordMemory.next(previous, grade: grade, at: Date(timeIntervalSince1970: event.at))
                try db.execute("""
                    INSERT INTO main.word_reviews(word,at,grade,mode,seconds,fresh,stability,difficulty,due)
                    VALUES(?,?,?,?,?,?,?,?,?)
                    """, [word, event.at, grade.rawValue, event.mode, event.seconds, previous == nil,
                          next.stability, next.difficulty, next.due])
                previous = next
            }
            added += events.count
        }
        return (added, byWord.count)
    }

    private static func memory(_ row: SQLiteDB.Row) -> WordMemory? {
        guard let at = row.double("at"), let stability = row.double("stability"),
              let difficulty = row.double("difficulty"), let due = row.double("due") else { return nil }
        return WordMemory(reviewed: Date(timeIntervalSince1970: at), stability: stability,
                          difficulty: difficulty, due: Date(timeIntervalSince1970: due))
    }

    // MARK: 快照和备份

    /// A consistent copy for the phone, without the Mac's unfinished work.
    static func snapshot(of studyPath: String, to target: URL) throws {
        let fm = FileManager.default
        try? fm.removeItem(at: target)
        do {
            let source = try SQLiteDB(path: studyPath)
            try source.execute("VACUUM INTO ?", [target.path])
        }
        do {
            let copy = try SQLiteDB(path: target.path)
            // A single self-contained file: the phone replaces its database with it.
            _ = try copy.query("PRAGMA journal_mode=DELETE")
            try copy.executeScript("""
                DELETE FROM word_rounds WHERE finished IS NULL;
                DELETE FROM word_use_rounds WHERE finished IS NULL;
                DELETE FROM daily_briefs WHERE finished IS NULL;
                """)
        }
    }

    /// Copy the Mac's records aside before every merge, keeping the newest few.
    @discardableResult
    static func backup(_ studyPath: String, into folder: URL, keep: Int = 5, now: Date = Date()) throws -> URL {
        let fm = FileManager.default
        try fm.createDirectory(at: folder, withIntermediateDirectories: true)
        let stamp = DateFormatter()
        stamp.locale = Locale(identifier: "en_US_POSIX")
        stamp.dateFormat = "yyyyMMdd-HHmmss"
        let target = folder.appendingPathComponent("study-\(stamp.string(from: now)).db")
        try? fm.removeItem(at: target)
        try SQLiteDB(path: studyPath).execute("VACUUM INTO ?", [target.path])
        let saved = (try? fm.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil)) ?? []
        for old in saved.filter({ $0.lastPathComponent.hasPrefix("study-") && $0.pathExtension == "db" })
            .sorted(by: { $0.lastPathComponent > $1.lastPathComponent }).dropFirst(keep) {
            try? fm.removeItem(at: old)
        }
        return target
    }

    static var backupFolder: URL { Paths.dataDir.appendingPathComponent("phone-sync-backups", isDirectory: true) }
}

// MARK: - 请求处理（与网络层无关，方便测试）

struct PhoneSyncRequest {
    var method: String
    var path: String
    /// Header names are lowercased.
    var headers: [String: String]
    var body: Data
}

struct PhoneSyncResponse {
    var status: Int
    var headers: [String: String] = [:]
    var body = Data()

    static func json(_ status: Int, _ object: [String: Any]) -> PhoneSyncResponse {
        let body = (try? JSONSerialization.data(withJSONObject: object, options: [.sortedKeys])) ?? Data("{}".utf8)
        return PhoneSyncResponse(status: status, headers: ["Content-Type": "application/json; charset=utf-8"], body: body)
    }

    static func error(_ status: Int, _ message: String) -> PhoneSyncResponse { json(status, ["error": message]) }
}

/// One pairing session. The code is shown on the Mac and typed or scanned on the phone.
final class PhoneSyncService: @unchecked Sendable {
    struct Synced {
        var device: String
        var report: PhoneSync.Report
    }

    static let maxFailures = 10
    /// Header values stay ASCII: anything else is percent-encoded.
    static let headerSafe = CharacterSet(charactersIn: "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~")

    let code: String
    let studyPath: String
    let backupFolder: URL
    let macName: String
    /// Exam date in seconds since 1970, 0 when unset.
    var examDate: () -> Double
    var setExamDate: (Double) -> Void
    var onSynced: ((Synced) -> Void)?
    var onLockout: (() -> Void)?
    private(set) var failures = 0
    private let lock = NSLock()

    init(code: String = PhoneSyncService.newCode(), studyPath: String = Paths.studyDB.path,
         backupFolder: URL = PhoneSync.backupFolder, macName: String,
         examDate: @escaping () -> Double, setExamDate: @escaping (Double) -> Void) {
        self.code = code
        self.studyPath = studyPath
        self.backupFolder = backupFolder
        self.macName = macName
        self.examDate = examDate
        self.setExamDate = setExamDate
    }

    static func newCode() -> String {
        var generator = SystemRandomNumberGenerator()
        return String(format: "%06d", Int.random(in: 0..<1_000_000, using: &generator))
    }

    func handle(_ request: PhoneSyncRequest) -> PhoneSyncResponse {
        lock.lock()
        defer { lock.unlock() }
        guard failures < Self.maxFailures else { return .error(429, "配对码错误次数过多，请在 Mac 上重新开始配对。") }
        guard authorized(request) else {
            failures += 1
            if failures == Self.maxFailures { onLockout?() }
            return .error(401, "配对码不对，请核对 Mac 上显示的 6 位数字。")
        }
        switch (request.method, request.path) {
        case ("GET", "/v1/hello"):
            return .json(200, ["app": "IELTS Studio", "protocol": PhoneSync.protocolVersion, "name": macName])
        case ("POST", "/v1/sync"):
            return sync(request)
        default:
            return .error(404, "不支持的请求")
        }
    }

    private func authorized(_ request: PhoneSyncRequest) -> Bool {
        guard let value = request.headers["authorization"], value.hasPrefix("Bearer ") else { return false }
        let given = Array(value.dropFirst(7).utf8), expected = Array(code.utf8)
        guard given.count == expected.count else { return false }
        return zip(given, expected).reduce(0) { $0 | ($1.0 ^ $1.1) } == 0
    }

    private func sync(_ request: PhoneSyncRequest) -> PhoneSyncResponse {
        guard let version = Int(request.headers["x-ielts-protocol"] ?? "") else {
            return .error(400, "请求缺少协议版本，请更新安卓版。")
        }
        guard version <= PhoneSync.protocolVersion else {
            return .error(409, "手机上的 IELTS Studio 比 Mac 版新，请先更新 Mac 版再同步。")
        }
        let fm = FileManager.default
        let folder = fm.temporaryDirectory.appendingPathComponent("phone-sync-\(UUID().uuidString)", isDirectory: true)
        defer { try? fm.removeItem(at: folder) }
        do {
            try fm.createDirectory(at: folder, withIntermediateDirectories: true)
            let upload = folder.appendingPathComponent("phone.db"), snapshot = folder.appendingPathComponent("snapshot.db")
            try request.body.write(to: upload)
            try PhoneSync.backup(studyPath, into: backupFolder)
            let report = try PhoneSync.merge(phone: upload, into: studyPath)
            // Fill in an exam date the Mac does not have yet; never overwrite one.
            if examDate() <= 0, let phone = Double(request.headers["x-exam-date"] ?? ""), phone > 0 { setExamDate(phone) }
            try PhoneSync.snapshot(of: studyPath, to: snapshot)
            let body = try Data(contentsOf: snapshot)
            let device = request.headers["x-ielts-device"]?.removingPercentEncoding ?? "安卓手机"
            onSynced?(Synced(device: device, report: report))
            return PhoneSyncResponse(status: 200, headers: [
                "Content-Type": "application/vnd.sqlite3",
                "X-IELTS-Protocol": "\(PhoneSync.protocolVersion)",
                "X-Exam-Date": "\(Int(examDate()))",
                "X-Merge": report.header,
                "X-Mac-Name": macName.addingPercentEncoding(withAllowedCharacters: Self.headerSafe) ?? "Mac",
            ], body: body)
        } catch let failure as PhoneSync.Failure {
            return .error(422, failure.localizedDescription)
        } catch {
            return .error(500, "Mac 合并时出错：\(error.localizedDescription)")
        }
    }
}
