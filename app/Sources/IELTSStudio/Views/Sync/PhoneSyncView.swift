import AppKit
import CoreImage.CIFilterBuiltins
import SwiftUI

/// 一次配对：在局域网里等手机连上来。离开这一页、点停止或 15 分钟后自动结束。
@Observable
final class PhoneSyncSession {
    enum Phase: Equatable {
        case starting, waiting, failed(String)
    }

    static let lifetime: TimeInterval = 15 * 60

    private(set) var phase = Phase.starting
    private(set) var port: UInt16 = 0
    private(set) var addresses = LocalNetwork.addresses()
    private(set) var last: PhoneSyncHistory.Entry?
    let code: String
    let macName: String
    private let server: PhoneSyncServer
    @ObservationIgnored private var expiry: DispatchWorkItem?
    @ObservationIgnored var onEnded: (() -> Void)?

    /// `onSynced` runs on the main queue after each merge.
    init(onSynced: @escaping (PhoneSyncHistory.Entry) -> Void) {
        let name = LocalNetwork.computerName
        let service = PhoneSyncService(macName: name,
                                       examDate: { UserDefaults.standard.double(forKey: "examDate") },
                                       setExamDate: { UserDefaults.standard.set($0, forKey: "examDate") })
        code = service.code
        macName = name
        server = PhoneSyncServer(handle: service.handle)
        server.onEvent = { [weak self] event in
            guard let self else { return }
            switch event {
            case .ready(let port):
                self.port = port
                self.phase = .waiting
            case .failed(let message):
                self.phase = .failed(message)
            }
        }
        service.onSynced = { [weak self] synced in
            let entry = PhoneSyncHistory.Entry(at: Date(), device: synced.device, summary: synced.report.summary)
            DispatchQueue.main.async {
                PhoneSyncHistory.add(entry)
                self?.last = entry
                self?.extend()
                onSynced(entry)
            }
        }
        service.onLockout = { [weak self] in
            DispatchQueue.main.async {
                self?.server.stop()
                self?.phase = .failed("配对码错误次数过多，已停止。确认是自己的手机后，再点「开始配对」。")
            }
        }
        server.start()
        extend()
    }

    deinit { server.stop() }

    func stop() {
        expiry?.cancel()
        server.stop()
    }

    /// Restart the countdown after a sync, so a second phone or a retry still finds the Mac.
    private func extend() {
        expiry?.cancel()
        let item = DispatchWorkItem { [weak self] in
            self?.stop()
            self?.onEnded?()
        }
        expiry = item
        DispatchQueue.main.asyncAfter(deadline: .now() + Self.lifetime, execute: item)
    }

    var payload: String { Self.payload(addresses: addresses, port: port, code: code, name: macName) }

    /// What the phone scans: every address it can try, the port, the code and a display name.
    static func payload(addresses: [String], port: UInt16, code: String, name: String) -> String {
        var parts = URLComponents()
        parts.scheme = "ieltsstudio"
        parts.host = "sync"
        parts.queryItems = [
            URLQueryItem(name: "v", value: "\(PhoneSync.protocolVersion)"),
            URLQueryItem(name: "h", value: addresses.prefix(4).joined(separator: ",")),
            URLQueryItem(name: "p", value: "\(port)"),
            URLQueryItem(name: "c", value: code),
            URLQueryItem(name: "n", value: name),
        ]
        return parts.string ?? ""
    }
}

/// 最近几次手机同步，存在偏好设置里。
enum PhoneSyncHistory {
    struct Entry: Codable, Hashable, Identifiable {
        var at: Date
        var device: String
        var summary: String
        var id: Date { at }
    }

    private static let key = "phoneSyncHistory"

    static func load() -> [Entry] {
        guard let data = UserDefaults.standard.data(forKey: key) else { return [] }
        return (try? JSONDecoder().decode([Entry].self, from: data)) ?? []
    }

    static func add(_ entry: Entry) {
        let all = Array(([entry] + load()).prefix(8))
        if let data = try? JSONEncoder().encode(all) { UserDefaults.standard.set(data, forKey: key) }
    }
}

enum QRCode {
    /// Sharp black-on-white modules, scaled without smoothing.
    static func image(_ text: String) -> NSImage? {
        let filter = CIFilter.qrCodeGenerator()
        filter.message = Data(text.utf8)
        filter.correctionLevel = "M"
        guard let output = filter.outputImage?.transformed(by: CGAffineTransform(scaleX: 12, y: 12)),
              let cg = CIContext().createCGImage(output, from: output.extent) else { return nil }
        return NSImage(cgImage: cg, size: NSSize(width: output.extent.width, height: output.extent.height))
    }
}

struct PhoneSyncView: View {
    @Environment(AppModel.self) private var app
    @State private var session: PhoneSyncSession?
    @State private var history = PhoneSyncHistory.load()

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: Metrics.sectionGap) {
                PageHeader(title: "手机同步", subtitle: subtitle, symbol: "iphone", tint: .teal) {
                    if session == nil {
                        Button(action: start) { Label("开始配对", systemImage: "qrcode") }
                            .buttonStyle(.glassProminent)
                    } else {
                        Button(action: stop) { Label("停止", systemImage: "stop.fill") }
                            .buttonStyle(.glass)
                    }
                }
                .controlSize(.large)

                if let session {
                    PairingCard(session: session)
                } else {
                    GlassCard(tint: .teal) {
                        VStack(alignment: .leading, spacing: 10) {
                            Label("在安卓版的「设置 → 与 Mac 同步」里扫码，两边的背词记录就会合并到一起。", systemImage: "arrow.triangle.2.circlepath")
                                .font(.headline)
                            Text("Mac 先备份自己的学习记录，再合并手机上传的复习、作答和完成的轮次，然后把合并后的记录发回手机。重复同步不会重复计入。")
                                .foregroundStyle(.secondary)
                            Text("没做完的一轮留在开始它的那台设备上。题库和录音不会传到手机。")
                                .foregroundStyle(.secondary)
                        }
                    }
                }

                if !history.isEmpty {
                    VStack(alignment: .leading, spacing: 10) {
                        SectionTitle(title: "最近同步")
                        ListPanel {
                            ForEach(history) { entry in
                                if entry != history.first { RowDivider() }
                                HStack(spacing: 12) {
                                    Image(systemName: "iphone").foregroundStyle(.teal)
                                    Text(entry.device).fontWeight(.semibold)
                                    Text(entry.summary).foregroundStyle(.secondary)
                                    Spacer()
                                    Text(entry.at.formatted(.dateTime.month().day().hour().minute()))
                                        .font(.caption).foregroundStyle(.secondary)
                                }
                                .padding(.vertical, 11).padding(.horizontal, 16)
                            }
                        }
                    }
                }

                GlassCard {
                    HStack(spacing: 12) {
                        VStack(alignment: .leading, spacing: 4) {
                            Text("合并前的备份").font(.headline)
                            Text("每次合并前都会把 Mac 上的 study.db 另存一份，保留最近 5 份。恢复方法与「设置 › 学习记录备份」相同。")
                                .font(.callout).foregroundStyle(.secondary)
                        }
                        Spacer(minLength: 8)
                        Button("在 Finder 中显示") {
                            try? FileManager.default.createDirectory(at: PhoneSync.backupFolder, withIntermediateDirectories: true)
                            NSWorkspace.shared.open(PhoneSync.backupFolder)
                        }
                        .buttonStyle(.glass)
                    }
                }
            }
            .pageContent()
        }
        .scrollEdgeEffectStyle(.soft, for: .top)
        .pageChrome("手机同步", tint: .teal)
        .onDisappear(perform: stop)
    }

    private var subtitle: String {
        if let last = history.first { return "上次同步 \(last.at.formatted(.dateTime.month().day().hour().minute())) · \(last.device)" }
        return "还没有和手机同步过"
    }

    private func start() {
        let session = PhoneSyncSession { _ in
            history = PhoneSyncHistory.load()
            app.refresh()
        }
        session.onEnded = { stop() }
        self.session = session
    }

    private func stop() {
        session?.stop()
        session = nil
    }
}

private struct PairingCard: View {
    let session: PhoneSyncSession

    var body: some View {
        GlassCard(tint: .teal) { PairingDetails(session: session) }
    }
}

/// The QR code, address and code. Separate from the glass card so a test can render it.
struct PairingDetails: View {
    let session: PhoneSyncSession

    var body: some View {
            HStack(alignment: .top, spacing: 24) {
                Group {
                    if session.phase == .waiting, !session.addresses.isEmpty, let image = QRCode.image(session.payload) {
                        Image(nsImage: image).interpolation(.none).resizable().scaledToFit()
                    } else {
                        ProgressView().controlSize(.large)
                    }
                }
                .frame(width: 210, height: 210)
                .padding(14)
                .background(.white, in: .rect(cornerRadius: 16))

                VStack(alignment: .leading, spacing: 12) {
                    status
                    if session.phase == .waiting, let address = session.addresses.first {
                        Text("在安卓版的「设置 → 与 Mac 同步」里扫描左侧二维码。扫不了时，选「手动输入」：")
                            .foregroundStyle(.secondary)
                        Grid(alignment: .leading, horizontalSpacing: 14, verticalSpacing: 8) {
                            GridRow {
                                Text("地址").foregroundStyle(.secondary)
                                Text(verbatim: "\(address):\(session.port)").font(.title3.monospaced()).textSelection(.enabled)
                            }
                            GridRow {
                                Text("配对码").foregroundStyle(.secondary)
                                Text(verbatim: "\(session.code.prefix(3)) \(session.code.suffix(3))")
                                    .font(.title.monospaced().weight(.semibold)).textSelection(.enabled)
                            }
                        }
                        if session.addresses.count > 1 {
                            Text("其他地址：" + session.addresses.dropFirst().joined(separator: "、") + "（二维码里都有，手机会依次尝试）")
                                .font(.caption).foregroundStyle(.secondary)
                        }
                        Text("手机和 Mac 要连同一个 Wi-Fi。15 分钟内没有同步会自动停止。")
                            .font(.caption).foregroundStyle(.secondary)
                    }
                }
                Spacer(minLength: 0)
            }
    }

    @ViewBuilder private var status: some View {
        switch session.phase {
        case .starting:
            Label("正在开启局域网服务…", systemImage: "antenna.radiowaves.left.and.right").font(.headline)
        case .failed(let message):
            Label(message, systemImage: "xmark.octagon").font(.headline).foregroundStyle(.red)
        case .waiting:
            if session.addresses.isEmpty {
                Label("没有找到局域网地址。请先把 Mac 连上 Wi-Fi，再重新开始配对。", systemImage: "wifi.exclamationmark")
                    .font(.headline).foregroundStyle(.orange)
            } else if let last = session.last {
                Label("已和 \(last.device) 同步：\(last.summary)", systemImage: "checkmark.circle.fill")
                    .font(.headline).foregroundStyle(Color.correct)
            } else {
                Label("等待手机连接…", systemImage: "antenna.radiowaves.left.and.right")
                    .font(.headline)
                    .symbolEffect(.variableColor.iterative, options: .repeating)
            }
        }
    }
}
