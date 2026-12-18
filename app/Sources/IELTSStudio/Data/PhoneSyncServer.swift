import Foundation
import Network
import SystemConfiguration

/// 极简 HTTP/1.1 服务：一个连接只处理一个请求，只在「手机同步」页开始配对后运行。
/// 请求依次处理，合并不会并发。
final class PhoneSyncServer: @unchecked Sendable {
    enum Event: Equatable {
        case ready(port: UInt16)
        case failed(String)
    }

    /// The port shown for manual entry; another free port is used if it is taken.
    static let preferredPort: UInt16 = 52580
    static let maxBody = 256 << 20

    private let queue = DispatchQueue(label: "phone.sync.server")
    private let handle: (PhoneSyncRequest) -> PhoneSyncResponse
    private var listener: NWListener?
    /// Called on the main queue.
    var onEvent: ((Event) -> Void)?

    init(handle: @escaping (PhoneSyncRequest) -> PhoneSyncResponse) {
        self.handle = handle
    }

    func start(port: UInt16 = PhoneSyncServer.preferredPort) {
        queue.async { self.listen(on: port) }
    }

    func stop() {
        queue.async {
            self.listener?.cancel()
            self.listener = nil
        }
    }

    private func listen(on port: UInt16) {
        let parameters = NWParameters.tcp
        parameters.allowLocalEndpointReuse = true
        let endpoint = port == 0 ? NWEndpoint.Port.any : NWEndpoint.Port(rawValue: port) ?? .any
        guard let listener = try? NWListener(using: parameters, on: endpoint) else {
            return port == 0 ? emit(.failed("无法开启局域网服务")) : listen(on: 0)
        }
        listener.newConnectionHandler = { [weak self] connection in self?.accept(connection) }
        listener.stateUpdateHandler = { [weak self, weak listener] state in
            guard let self, let listener else { return }
            switch state {
            case .ready:
                self.emit(.ready(port: listener.port?.rawValue ?? port))
            case .failed(let error):
                listener.cancel()
                guard self.listener === listener else { return }
                self.listener = nil
                // The fixed port may be taken by another copy of the app; any free port works with the QR code.
                if port != 0 { self.listen(on: 0) } else { self.emit(.failed("局域网服务出错：\(error.localizedDescription)")) }
            default:
                break
            }
        }
        self.listener = listener
        listener.start(queue: queue)
    }

    private func emit(_ event: Event) {
        DispatchQueue.main.async { self.onEvent?(event) }
    }

    private func accept(_ connection: NWConnection) {
        let timeout = DispatchWorkItem { connection.cancel() }
        queue.asyncAfter(deadline: .now() + 120, execute: timeout)
        connection.start(queue: queue)
        receive(connection, buffer: Data(), timeout: timeout)
    }

    private func receive(_ connection: NWConnection, buffer: Data, timeout: DispatchWorkItem) {
        connection.receive(minimumIncompleteLength: 1, maximumLength: 1 << 20) { [weak self] data, _, complete, error in
            guard let self else { return connection.cancel() }
            var buffer = buffer
            if let data { buffer.append(data) }
            switch Self.parse(buffer) {
            case .incomplete:
                if complete || error != nil { return connection.cancel() }
                self.receive(connection, buffer: buffer, timeout: timeout)
            case .invalid(let status):
                self.send(.error(status, "请求格式不对"), on: connection, timeout: timeout)
            case .request(let request):
                self.send(self.handle(request), on: connection, timeout: timeout)
            }
        }
    }

    private func send(_ response: PhoneSyncResponse, on connection: NWConnection, timeout: DispatchWorkItem) {
        var head = "HTTP/1.1 \(response.status) \(Self.reason(response.status))\r\n"
        var headers = response.headers
        headers["Content-Length"] = "\(response.body.count)"
        headers["Connection"] = "close"
        for (name, value) in headers.sorted(by: { $0.key < $1.key }) { head += "\(name): \(value)\r\n" }
        var data = Data((head + "\r\n").utf8)
        data.append(response.body)
        connection.send(content: data, contentContext: .finalMessage, isComplete: true, completion: .contentProcessed { _ in
            timeout.cancel()
            connection.cancel()
        })
    }

    enum Parsed {
        case incomplete
        case invalid(Int)
        case request(PhoneSyncRequest)
    }

    static func parse(_ data: Data) -> Parsed {
        guard let end = data.range(of: Data("\r\n\r\n".utf8)) else {
            return data.count > 32 << 10 ? .invalid(431) : .incomplete
        }
        guard let head = String(data: data[data.startIndex..<end.lowerBound], encoding: .utf8) else { return .invalid(400) }
        var lines = head.components(separatedBy: "\r\n")
        let start = lines.removeFirst().split(separator: " ")
        guard start.count == 3 else { return .invalid(400) }
        var headers = [String: String]()
        for line in lines {
            guard let colon = line.firstIndex(of: ":") else { continue }
            let name = line[..<colon].trimmingCharacters(in: .whitespaces).lowercased()
            headers[name] = line[line.index(after: colon)...].trimmingCharacters(in: .whitespaces)
        }
        if headers["transfer-encoding"] != nil { return .invalid(411) }
        guard let length = Int(headers["content-length"] ?? "0"), length >= 0 else { return .invalid(400) }
        guard length <= maxBody else { return .invalid(413) }
        let available = data.distance(from: end.upperBound, to: data.endIndex)
        guard available >= length else { return .incomplete }
        let bodyStart = end.upperBound
        let body = Data(data[bodyStart..<data.index(bodyStart, offsetBy: length)])
        return .request(PhoneSyncRequest(method: String(start[0]), path: String(start[1]), headers: headers, body: body))
    }

    private static func reason(_ status: Int) -> String {
        switch status {
        case 200: return "OK"
        case 400: return "Bad Request"
        case 401: return "Unauthorized"
        case 404: return "Not Found"
        case 409: return "Conflict"
        case 411: return "Length Required"
        case 413: return "Payload Too Large"
        case 422: return "Unprocessable Content"
        case 429: return "Too Many Requests"
        case 431: return "Request Header Fields Too Large"
        default: return "Error"
        }
    }
}

/// 本机在局域网里的地址，用于二维码和手动输入。
enum LocalNetwork {
    /// IPv4 addresses, Wi-Fi and Ethernet first, then VPNs such as Tailscale.
    static func addresses() -> [String] {
        var found: [(rank: Int, order: Int, ip: String)] = []
        var list: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&list) == 0, let first = list else { return [] }
        defer { freeifaddrs(list) }
        for (order, item) in sequence(first: first, next: { $0.pointee.ifa_next }).enumerated() {
            let flags = Int32(item.pointee.ifa_flags)
            guard let address = item.pointee.ifa_addr, address.pointee.sa_family == UInt8(AF_INET),
                  flags & IFF_UP != 0, flags & IFF_RUNNING != 0, flags & IFF_LOOPBACK == 0 else { continue }
            var host = [CChar](repeating: 0, count: Int(NI_MAXHOST))
            guard getnameinfo(address, socklen_t(address.pointee.sa_len), &host, socklen_t(host.count),
                              nil, 0, NI_NUMERICHOST) == 0 else { continue }
            let ip = String(cString: host)
            guard !ip.hasPrefix("169.254."), !found.contains(where: { $0.ip == ip }) else { continue }
            let name = String(cString: item.pointee.ifa_name)
            found.append((name == "en0" ? 0 : name.hasPrefix("en") ? 1 : 2, order, ip))
        }
        return found.sorted { ($0.rank, $0.order) < ($1.rank, $1.order) }.map(\.ip)
    }

    /// The computer name from System Settings, such as "Alex's MacBook Pro".
    static var computerName: String {
        (SCDynamicStoreCopyComputerName(nil, nil) as String?) ?? Host.current().localizedName ?? "Mac"
    }
}
