import SwiftUI

struct RootView: View {
    @Environment(AppModel.self) private var app
    @Environment(\.openWindow) private var openWindow

    var body: some View {
        @Bindable var app = app
        NavigationSplitView {
            List(selection: $app.selection) {
                Section {
                    row(.today)
                }
                Section("练习") {
                    row(.listening)
                    row(.reading)
                    row(.writing)
                    row(.speaking)
                    row(.mock)
                }
                Section("精练") {
                    row(.dictation)
                    row(.vocab)
                }
                Section("复盘") {
                    row(.wrongBook, badge: app.dueCount)
                    row(.coach)
                    row(.stats)
                }
                Section("同步") {
                    row(.sync)
                    row(.phone)
                }
            }
            .navigationSplitViewColumnWidth(min: 200, ideal: 220, max: 260)
            .safeAreaInset(edge: .bottom) { SidebarSyncBadge().padding(12) }
        } detail: {
            PageHost()
        }
        .onAppear {
            app.refresh()
            // 启动参数 -openExam <unitId>：直接打开一篇题
            let args = UserDefaults.standard.volatileDomain(forName: UserDefaults.argumentDomain)
            if let id = args["openExam"] as? String { openWindow(id: "exam", value: id) }
            if let id = args["openWriting"] as? String { openWindow(id: "writing", value: id) }
            // 调试用：启动参数 -demoSwitch mock,listening,stats 依次切页（每 1.5 秒），检查切页是否生效
            if let seq = args["demoSwitch"] as? String {
                let items = seq.split(separator: ",").compactMap { SidebarItem(rawValue: String($0)) }
                Task { @MainActor in
                    for item in items {
                        try? await Task.sleep(for: .seconds(1.5))
                        app.selection = item
                    }
                }
            }
        }
    }

    /// 侧边栏一行。用 tag 标明这一行对应的页面，选中时列表把它写回 app.selection
    private func row(_ item: SidebarItem, badge: Int = 0) -> some View {
        Label(item.title, systemImage: item.symbol)
            .badge(badge)
            .tag(item)
    }
}

/// 详情区。单独成一个视图，在自己的 body 里读取当前选中的页面：
/// NavigationSplitView 的 detail 闭包里读到的值不一定会触发刷新，放在这里依赖关系是明确的。
private struct PageHost: View {
    @Environment(AppModel.self) private var app
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    /// 切页：旧页立刻退场，新页淡入并轻轻上浮。同一时刻只渲染一页，玻璃不会叠两层
    private var pageTransition: AnyTransition {
        .asymmetric(insertion: reduceMotion ? .opacity : .opacity.combined(with: .offset(y: 8)),
                    removal: .identity)
    }

    var body: some View {
        let selection = app.selection ?? .today
        ZStack {
            page(selection)
                .id(selection)
                .transition(pageTransition)
        }
        .animation(.smooth(duration: 0.28), value: selection)
    }

    @ViewBuilder private func page(_ item: SidebarItem) -> some View {
        switch item {
        case .today: TodayView()
        case .listening: LibraryView(channel: .listening)
        case .reading: LibraryView(channel: .reading)
        case .writing: WritingLibraryView()
        case .speaking: SpeakingView()
        case .mock: MockView()
        case .dictation: DictationView()
        case .vocab: VocabView()
        case .wrongBook: WrongBookView()
        case .coach: CoachView()
        case .stats: StatsView()
        case .sync: SyncView()
        case .phone: PhoneSyncView()
        }
    }
}

/// 侧边栏底部的同步状态小卡片
struct SidebarSyncBadge: View {
    @Environment(AppModel.self) private var app
    @Environment(\.openWindow) private var openWindow

    var body: some View {
        let s = app.sync.status
        let total = s.units.filter { $0.key != "writing" }.values.reduce(0, +)
        let syncing = app.sync.isRunning || s.runningSince != nil
        let empty = s.units.values.reduce(0, +) == 0
        let needsContent = s.content < s.units.values.reduce(0, +)
        let label = syncing ? "正在同步…" : (empty ? "题库为空" : (needsContent || s.answers < total ? "部分已同步" : "题库已同步"))
        let icon = syncing ? "arrow.triangle.2.circlepath" : (empty ? "tray" : (needsContent || s.answers < total ? "arrow.down" : "checkmark"))
        HStack(spacing: 10) {
            ZStack {
                ProgressRing(value: total == 0 ? 0 : Double(s.answers) / Double(total), color: .correct, lineWidth: 4)
                    .frame(width: 26, height: 26)
                Image(systemName: icon)
                    .font(.system(size: 10, weight: .bold))
                    .symbolEffect(.rotate, options: .repeating, isActive: app.sync.isRunning || s.runningSince != nil)
            }
            VStack(alignment: .leading, spacing: 1) {
                Text(label)
                    .font(.caption.weight(.semibold))
                Text(empty ? "查看同步选项" : "答案 \(s.answers)/\(total)")
                    .font(.caption2).foregroundStyle(.secondary)
                    .contentTransition(.numericText())
            }
            Spacer(minLength: 0)
        }
        .padding(10)
        .glassEffect(.regular, in: .rect(cornerRadius: 14))
        .onTapGesture { app.selection = .sync }
    }
}
