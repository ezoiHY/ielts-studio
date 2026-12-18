import AppKit
import SwiftUI
import XCTest
@testable import IELTSStudio

final class PhoneSyncTests: XCTestCase {
    private let start = Calendar.current.date(bySettingHour: 9, minute: 0, second: 0, of: Date())!
    private var folder: URL!

    override func setUpWithError() throws {
        folder = FileManager.default.temporaryDirectory.appendingPathComponent("phone-sync-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    }

    override func tearDownWithError() throws {
        try? FileManager.default.removeItem(at: folder)
    }

    private func path(_ name: String) -> String { folder.appendingPathComponent(name).path }

    /// What the phone uploads: a consistent single-file copy of its database.
    private func upload(_ store: StudyStore, _ name: String = "upload.db") throws -> URL {
        let url = folder.appendingPathComponent(name)
        try? FileManager.default.removeItem(at: url)
        try XCTUnwrap(store.db).execute("VACUUM INTO ?", [url.path])
        return url
    }

    func testReviewsReplayInTimeOrderAndMergeIsIdempotent() throws {
        let mac = StudyStore(databasePath: path("mac.db")), phone = StudyStore(databasePath: path("phone.db"))
        let d1 = start.addingTimeInterval(86400), d2 = start.addingTimeInterval(2 * 86400)
        let first = try mac.gradeWord("evidence", previous: nil, grade: .good, mode: .recall, seconds: 5, at: start)
        try mac.gradeWord("evidence", previous: first, grade: .hard, mode: .spell, seconds: 6, at: d2)
        try phone.gradeWord("evidence", previous: nil, grade: .again, mode: .recall, seconds: 7, at: d1)
        try phone.gradeWord("sustainable", previous: nil, grade: .easy, mode: .recall, seconds: 3, at: d1.addingTimeInterval(60))

        let report = try PhoneSync.merge(phone: upload(phone), into: path("mac.db"))
        XCTAssertEqual(report.reviews, 2)
        XCTAssertEqual(report.replayed, 2)

        // The phone's review lands between the Mac's two, and the chain is recomputed around it.
        let e0 = WordMemory.next(nil, grade: .good, at: start)
        let e1 = WordMemory.next(e0, grade: .again, at: d1)
        let e2 = WordMemory.next(e1, grade: .hard, at: d2)
        let rows = try XCTUnwrap(mac.db).query("SELECT * FROM word_reviews WHERE word='evidence' ORDER BY id")
        XCTAssertEqual(rows.compactMap { $0.double("at") }, [start, d1, d2].map(\.timeIntervalSince1970))
        XCTAssertEqual(rows.compactMap { $0.int("fresh") }, [1, 0, 0])
        XCTAssertEqual(rows.compactMap { $0.string("mode") }, ["recall", "recall", "spell"])
        XCTAssertEqual(rows.compactMap { $0.double("stability") }, [e0, e1, e2].map(\.stability))
        XCTAssertEqual(rows.compactMap { $0.double("due") }, [e0, e1, e2].map(\.due.timeIntervalSince1970))
        let day = try mac.wordDay(minutes: 6, on: d2.addingTimeInterval(60))
        XCTAssertEqual(day.memory["evidence"], e2)
        XCTAssertEqual(day.memory["sustainable"], WordMemory.next(nil, grade: .easy, at: d1.addingTimeInterval(60)))

        XCTAssertTrue(try PhoneSync.merge(phone: upload(phone), into: path("mac.db")).isEmpty)
        XCTAssertEqual(mac.db?.scalar("SELECT count(*) FROM word_reviews") as Int?, 4)
        XCTAssertEqual(try mac.wordDay(minutes: 6, on: d2.addingTimeInterval(60)).memory, day.memory)
    }

    func testFinishedRoundsMergeInOrderAndTheMacRoundStaysResumable() throws {
        let mac = StudyStore(databasePath: path("mac.db")), phone = StudyStore(databasePath: path("phone.db"))
        var done = try phone.openRound(phone.roundDashboard(on: start))
        var answered = 0
        while done.current != nil {
            done = try phone.prepareCard(done)
            answered += 1
            done = try phone.recordRound(done, grade: .good, seconds: 5, memory: [:], at: start.addingTimeInterval(Double(answered * 5)))
        }
        // The phone leaves its next round half done; it must stay on the phone.
        let next = try phone.roundDashboard(on: start.addingTimeInterval(400))
        var open = try phone.prepareCard(phone.openRound(next))
        open = try phone.recordRound(open, grade: .good, seconds: 5, memory: next.day.memory, at: start.addingTimeInterval(410))

        let info = try mac.roundDashboard(on: start.addingTimeInterval(600))
        var active = try mac.openRound(info)
        for k in 0..<2 {
            active = try mac.prepareCard(active)
            active = try mac.recordRound(active, grade: .good, seconds: 4, memory: info.day.memory,
                                         at: start.addingTimeInterval(610 + Double(k)))
        }

        let report = try PhoneSync.merge(phone: upload(phone), into: path("mac.db"))
        XCTAssertEqual(report.rounds, 1)
        XCTAssertEqual(report.steps, answered + 1)
        let ids = try XCTUnwrap(mac.db).query("SELECT id FROM word_rounds ORDER BY rowid").compactMap { $0.string("id") }
        XCTAssertEqual(ids, [done.id, active.id])
        let times = try XCTUnwrap(mac.db).query("SELECT at FROM word_steps ORDER BY rowid").compactMap { $0.double("at") }
        XCTAssertEqual(times, times.sorted())
        XCTAssertEqual(times.count, answered + 1 + 2)

        let after = try mac.roundDashboard(on: start.addingTimeInterval(620))
        XCTAssertTrue(after.resuming)
        XCTAssertEqual(after.round.id, active.id)
        XCTAssertEqual(after.round.version, active.version)
        XCTAssertEqual(after.count, 1)
        XCTAssertEqual(Set(after.day.memory.keys), done.newWords)
        active = try mac.prepareCard(active)
        XCTAssertNoThrow(try mac.recordRound(active, grade: .good, seconds: 4, memory: after.day.memory,
                                             at: start.addingTimeInterval(630)))
        XCTAssertTrue(try PhoneSync.merge(phone: upload(phone), into: path("mac.db")).isEmpty)
    }

    func testPendingSupplementFollowsTimeAcrossDevices() throws {
        let mac = StudyStore(databasePath: path("mac.db")), phone = StudyStore(databasePath: path("phone.db"))
        let step = "INSERT INTO word_steps(round_id,step,word,phase,at,seconds,grade) VALUES(?,?,?,?,?,?,?)"
        let t1 = start.timeIntervalSince1970, t2 = t1 + 600, t3 = t1 + 1200
        // evidence: no sentence on the phone first, later practised on the Mac.
        try XCTUnwrap(phone.db).execute(step, ["P", 0, "evidence", "cloze", t1, 3, -1])
        try XCTUnwrap(mac.db).execute(step, ["M", 0, "evidence", "supplement", t2, 4, 2])
        // sustainable: practised on the Mac, then missed its sentence on the phone.
        try XCTUnwrap(mac.db).execute(step, ["M", 1, "sustainable", "supplement", t2 + 1, 4, 2])
        try XCTUnwrap(phone.db).execute(step, ["P", 1, "sustainable", "cloze", t3, 3, -1])

        XCTAssertEqual(try PhoneSync.merge(phone: upload(phone), into: path("mac.db")).steps, 2)
        let pending = try mac.roundDashboard(on: Date(timeIntervalSince1970: t3 + 60)).pending
        XCTAssertFalse(pending.contains("evidence"))
        XCTAssertTrue(pending.contains("sustainable"))
    }

    func testSentencesPlansAndUsedMarks() throws {
        let mac = StudyStore(databasePath: path("mac.db")), phone = StudyStore(databasePath: path("phone.db"))
        let sentence = "INSERT INTO word_sentences(fingerprint,word,sentence,answer,translation,source,used) VALUES(?,?,?,?,?,?,?)"
        try XCTUnwrap(mac.db).execute(sentence, ["a b", "evidence", "A b.", "evidence", "甲", "内置例句", nil])
        try XCTUnwrap(phone.db).execute(sentence, ["a b", "evidence", "A b.", "evidence", "甲", "内置例句", 1000.0])
        try XCTUnwrap(phone.db).execute(sentence, ["c d", "evidence", "C d.", "evidence", "乙", "内置例句", nil])
        let day = start.timeIntervalSince1970
        try XCTUnwrap(mac.db).execute("INSERT INTO word_plans(day,plan) VALUES(?,?)", [day, "mac"])
        try XCTUnwrap(phone.db).execute("INSERT INTO word_plans(day,plan) VALUES(?,?)", [day, "phone"])
        try XCTUnwrap(phone.db).execute("INSERT INTO word_plans(day,plan) VALUES(?,?)", [day + 86400, "next"])

        let report = try PhoneSync.merge(phone: upload(phone), into: path("mac.db"))
        XCTAssertEqual(report.sentences, 1)
        XCTAssertEqual(report.plans, 1)
        let db = try XCTUnwrap(mac.db)
        XCTAssertEqual(db.scalar("SELECT used FROM word_sentences WHERE fingerprint='a b'") as Double?, 1000)
        XCTAssertEqual(db.scalar("SELECT count(*) FROM word_sentences WHERE used IS NULL") as Int?, 1)
        XCTAssertEqual(db.scalar("SELECT plan FROM word_plans WHERE day=?", [day]) as String?, "mac")
        XCTAssertEqual(db.scalar("SELECT plan FROM word_plans WHERE day=?", [day + 86400]) as String?, "next")
    }

    func testSnapshotLeavesUnfinishedWorkOnTheMac() throws {
        let mac = StudyStore(databasePath: path("mac.db"))
        var earlier = WordRound(queue: [])
        earlier.finished = start.addingTimeInterval(-3600)
        let old = String(decoding: try JSONEncoder().encode(earlier), as: UTF8.self)
        try XCTUnwrap(mac.db).execute("INSERT INTO word_rounds(id,version,finished,state) VALUES('old',1,?,?)",
                                      [earlier.finished, old])
        let round = try mac.openRound(mac.roundDashboard(on: start))
        _ = try mac.recordRound(mac.prepareCard(round), grade: .good, seconds: 5, memory: [:], at: start)
        let target = folder.appendingPathComponent("snapshot.db")
        try PhoneSync.snapshot(of: path("mac.db"), to: target)

        XCTAssertFalse(FileManager.default.fileExists(atPath: target.path + "-wal"))
        let copy = try SQLiteDB(path: target.path)
        XCTAssertEqual(copy.scalar("PRAGMA journal_mode") as String?, "delete")
        XCTAssertEqual(try copy.query("SELECT id FROM word_rounds").compactMap { $0.string("id") }, ["old"])
        XCTAssertEqual(copy.scalar("SELECT count(*) FROM word_steps") as Int?, 1)
        // The Mac keeps its own round untouched.
        XCTAssertTrue(try mac.roundDashboard(on: start).resuming)
    }

    func testRejectsUploadsThatAreNotStudyRecords() throws {
        let mac = StudyStore(databasePath: path("mac.db"))
        _ = mac
        let junk = folder.appendingPathComponent("junk.db")
        try Data("not a database at all".utf8).write(to: junk)
        XCTAssertThrowsError(try PhoneSync.merge(phone: junk, into: path("mac.db"))) {
            XCTAssertTrue($0 is PhoneSync.Failure)
        }
        let other = folder.appendingPathComponent("other.db")
        try SQLiteDB(path: other.path).execute("CREATE TABLE notes(text TEXT)")
        XCTAssertThrowsError(try PhoneSync.merge(phone: other, into: path("mac.db"))) {
            XCTAssertTrue($0.localizedDescription.contains("word_reviews"))
        }
    }

    func testServiceChecksCodeProtocolAndReturnsSnapshot() throws {
        let phone = StudyStore(databasePath: path("phone.db"))
        _ = StudyStore(databasePath: path("mac.db"))
        try phone.gradeWord("evidence", previous: nil, grade: .good, mode: .recall, seconds: 5, at: start)
        var exam = 0.0
        var synced: PhoneSyncService.Synced?
        let service = PhoneSyncService(code: "123456", studyPath: path("mac.db"),
                                       backupFolder: folder.appendingPathComponent("backups"), macName: "测试 Mac",
                                       examDate: { exam }, setExamDate: { exam = $0 })
        service.onSynced = { synced = $0 }
        func request(_ method: String, _ path: String, code: String = "123456", headers: [String: String] = [:],
                     body: Data = Data()) -> PhoneSyncResponse {
            service.handle(PhoneSyncRequest(method: method, path: path,
                                            headers: headers.merging(["authorization": "Bearer \(code)"]) { a, _ in a }, body: body))
        }

        XCTAssertEqual(request("GET", "/v1/hello", code: "000000").status, 401)
        let hello = request("GET", "/v1/hello")
        XCTAssertEqual(hello.status, 200)
        let info = try XCTUnwrap(JSONSerialization.jsonObject(with: hello.body) as? [String: Any])
        XCTAssertEqual(info["protocol"] as? Int, PhoneSync.protocolVersion)
        XCTAssertEqual(info["name"] as? String, "测试 Mac")
        XCTAssertEqual(request("POST", "/v1/sync", headers: ["x-ielts-protocol": "\(PhoneSync.protocolVersion + 1)"]).status, 409)

        let body = try Data(contentsOf: upload(phone))
        let response = request("POST", "/v1/sync", headers: ["x-ielts-protocol": "1", "x-exam-date": "1790000000",
                                                              "x-ielts-device": "Pixel%208"], body: body)
        XCTAssertEqual(response.status, 200, String(decoding: response.body, as: UTF8.self))
        XCTAssertEqual(exam, 1_790_000_000)
        XCTAssertEqual(response.headers["X-Exam-Date"], "1790000000")
        XCTAssertEqual(response.headers["X-Merge"]?.hasPrefix("reviews=1;"), true)
        XCTAssertEqual(response.headers["X-Mac-Name"]?.removingPercentEncoding, "测试 Mac")
        XCTAssertEqual(synced?.device, "Pixel 8")
        XCTAssertEqual(synced?.report.reviews, 1)
        let snapshot = folder.appendingPathComponent("received.db")
        try response.body.write(to: snapshot)
        XCTAssertEqual(try SQLiteDB(path: snapshot.path).scalar("SELECT count(*) FROM word_reviews") as Int?, 1)
        let backups = try FileManager.default.contentsOfDirectory(atPath: folder.appendingPathComponent("backups").path)
        XCTAssertEqual(backups.count, 1)

        let invalid = request("POST", "/v1/sync", headers: ["x-ielts-protocol": "1"], body: Data("junk".utf8))
        XCTAssertEqual(invalid.status, 422)
        for _ in 0..<PhoneSyncService.maxFailures { _ = request("GET", "/v1/hello", code: "999999") }
        XCTAssertEqual(request("GET", "/v1/hello").status, 429)
    }

    func testHTTPParsingWaitsForTheWholeBody() throws {
        let head = "POST /v1/sync HTTP/1.1\r\nHost: mac\r\nAuthorization: Bearer 1\r\nContent-Length: 4\r\n\r\n"
        guard case .incomplete = PhoneSyncServer.parse(Data((head + "ab").utf8)) else { return XCTFail("expected incomplete") }
        guard case .request(let request) = PhoneSyncServer.parse(Data((head + "abcd").utf8)) else { return XCTFail("expected request") }
        XCTAssertEqual(request.method, "POST")
        XCTAssertEqual(request.headers["authorization"], "Bearer 1")
        XCTAssertEqual(request.body, Data("abcd".utf8))
        guard case .invalid(411) = PhoneSyncServer.parse(Data("POST / HTTP/1.1\r\nTransfer-Encoding: chunked\r\n\r\n".utf8)) else {
            return XCTFail("expected 411")
        }
    }

    func testServerRoundTripOverLoopback() throws {
        _ = StudyStore(databasePath: path("mac.db"))
        let service = PhoneSyncService(code: "246810", studyPath: path("mac.db"),
                                       backupFolder: folder.appendingPathComponent("backups"), macName: "Mac",
                                       examDate: { 0 }, setExamDate: { _ in })
        let server = PhoneSyncServer(handle: service.handle)
        let ready = expectation(description: "listening")
        var port: UInt16 = 0
        server.onEvent = { event in
            if case .ready(let p) = event { port = p; ready.fulfill() }
        }
        server.start(port: 0)
        wait(for: [ready], timeout: 5)
        defer { server.stop() }

        var request = URLRequest(url: URL(string: "http://127.0.0.1:\(port)/v1/hello")!)
        request.setValue("Bearer 246810", forHTTPHeaderField: "Authorization")
        let done = expectation(description: "response")
        var status = 0, body = Data()
        URLSession.shared.dataTask(with: request) { data, response, _ in
            status = (response as? HTTPURLResponse)?.statusCode ?? 0
            body = data ?? Data()
            done.fulfill()
        }.resume()
        wait(for: [done], timeout: 5)
        XCTAssertEqual(status, 200)
        XCTAssertEqual((try JSONSerialization.jsonObject(with: body) as? [String: Any])?["app"] as? String, "IELTS Studio")
    }

    /// Replaying a real database's history must reproduce what it stored, or a merge would
    /// silently reschedule words. Point IELTS_STUDY_COPY at a copy, never at the live file.
    func testReplayReproducesARealDatabase() throws {
        guard let copy = ProcessInfo.processInfo.environment["IELTS_STUDY_COPY"] else {
            throw XCTSkip("Set IELTS_STUDY_COPY to a copy of study.db to run this check.")
        }
        let db = try SQLiteDB(path: copy, readOnly: true)
        let rows = try db.query("SELECT word,at,grade,stability,difficulty,due FROM word_reviews ORDER BY word,id")
        var previous = [String: WordMemory](), mismatches = [String]()
        for row in rows {
            guard let word = row.string("word"), let at = row.double("at"), let grade = row.int("grade").flatMap({ VocabGrade(rawValue: $0) }),
                  let stability = row.double("stability"), let due = row.double("due") else { continue }
            let next = WordMemory.next(previous[word], grade: grade, at: Date(timeIntervalSince1970: at))
            if abs(next.stability - stability) > 1e-9 || abs(next.due.timeIntervalSince1970 - due) > 1e-6 { mismatches.append(word) }
            previous[word] = next
        }
        print("Replayed \(rows.count) reviews of \(previous.count) words, \(mismatches.count) mismatches")
        XCTAssertEqual(mismatches, [])
    }
}

/// Manual checks, skipped unless their environment variable is set.
final class PhoneSyncManualTests: XCTestCase {
    private var env: [String: String] { ProcessInfo.processInfo.environment }

    /// Render the pairing card and a QR code with a fixed payload for the phone's decoder test.
    /// IELTS_RENDER_DIR=<folder> swift test --filter testRenderPairingCard
    @MainActor
    func testRenderPairingCard() throws {
        guard let dir = env["IELTS_RENDER_DIR"].map({ URL(fileURLWithPath: $0, isDirectory: true) }) else {
            throw XCTSkip("Set IELTS_RENDER_DIR to render the pairing card.")
        }
        let session = PhoneSyncSession { _ in }
        defer { session.stop() }
        let deadline = Date().addingTimeInterval(5)
        while session.phase != .waiting && Date() < deadline { RunLoop.main.run(until: Date().addingTimeInterval(0.05)) }
        let card = PairingDetails(session: session).frame(width: 860).padding(24)
            .background(Color(nsColor: .windowBackgroundColor))
        let renderer = ImageRenderer(content: card)
        renderer.scale = 2
        try png(XCTUnwrap(renderer.nsImage), to: dir.appendingPathComponent("pairing-card.png"))
        let payload = PhoneSyncSession.payload(addresses: ["192.168.1.23", "100.64.0.8"], port: 52580, code: "135790", name: "测试 Mac")
        try png(XCTUnwrap(QRCode.image(payload)), to: dir.appendingPathComponent("sync-qr.png"))
        try payload.write(to: dir.appendingPathComponent("sync-qr.txt"), atomically: true, encoding: .utf8)
    }

    private func png(_ image: NSImage, to url: URL) throws {
        let cg = try XCTUnwrap(image.cgImage(forProposedRect: nil, context: nil, hints: nil))
        try XCTUnwrap(NSBitmapImageRep(cgImage: cg).representation(using: .png, properties: [:])).write(to: url)
    }

    /// Serve a copy of a study.db so the Android emulator can sync against it (via 10.0.2.2).
    /// IELTS_SYNC_DB=<copy> IELTS_SYNC_SERVE=<seconds> [IELTS_SYNC_COUNT=2] swift test --filter testServeForEmulator
    func testServeForEmulator() throws {
        guard let db = env["IELTS_SYNC_DB"], let seconds = env["IELTS_SYNC_SERVE"].flatMap(Double.init) else {
            throw XCTSkip("Set IELTS_SYNC_DB and IELTS_SYNC_SERVE to serve a database copy.")
        }
        _ = StudyStore(databasePath: db)
        var exam = Double(env["IELTS_SYNC_EXAM"] ?? "") ?? 0
        let backups = URL(fileURLWithPath: db).deletingLastPathComponent().appendingPathComponent("backups")
        let service = PhoneSyncService(code: env["IELTS_SYNC_CODE"] ?? "135790", studyPath: db, backupFolder: backups,
                                       macName: "测试 Mac", examDate: { exam }, setExamDate: { exam = $0 })
        let synced = expectation(description: "synced")
        synced.expectedFulfillmentCount = Int(env["IELTS_SYNC_COUNT"] ?? "") ?? 1
        service.onSynced = { result in
            print("SYNCED \(result.device): \(result.report.header) exam=\(Int(exam))")
            synced.fulfill()
        }
        let server = PhoneSyncServer(handle: service.handle)
        server.onEvent = { print("SERVER \($0)") }
        server.start()
        defer { server.stop() }
        wait(for: [synced], timeout: seconds)
    }
}
