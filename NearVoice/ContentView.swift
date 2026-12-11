import SwiftUI
import UIKit

struct ContentView: View {
    @EnvironmentObject var m: AppModel
    @State private var showIntro = true
    @State private var showRename = false
    @State private var draftName = ""
    @State private var credit = false

    var body: some View {
        ZStack {
            NV.bg.ignoresSafeArea()
            if showIntro {
                IntroView {
                    withAnimation(.easeOut(duration: 0.45)) { showIntro = false }
                    withAnimation(.easeIn(duration: 0.4).delay(0.3)) { credit = true }
                }
            } else {
                main
                if credit {
                    Text("made by：caoshidahaor/张睿达")
                        .font(.mono(14))
                        .foregroundColor(NV.dim)
                        .transition(.opacity)
                        .task {
                            try? await Task.sleep(nanoseconds: 1_800_000_000)
                            withAnimation(.easeOut(duration: 0.6)) { credit = false }
                        }
                }
            }
        }
        .preferredColorScheme(.dark)
        .onAppear {
            UIApplication.shared.isIdleTimerDisabled = true
            m.bootstrap()
        }
        .sheet(isPresented: $showRename) {
            renameSheet
        }
    }

    // MARK: - 主界面

    private var main: some View {
        GeometryReader { geo in
            let base = min(geo.size.width, geo.size.height)
            let pad = max(14, base * 0.035)
            VStack(alignment: .leading, spacing: 0) {
                header(base: base)
                Spacer(minLength: pad)
                center(base: base, width: geo.size.width)
                Spacer(minLength: pad)
                controls(base: base)
            }
            .padding(pad)
            .frame(width: min(geo.size.width, geo.size.width > 700 ? 660 : geo.size.width),
                   height: geo.size.height)
            .frame(maxWidth: .infinity)
        }
    }

    private func header(base: CGFloat) -> some View {
        VStack(alignment: .leading, spacing: base * 0.014) {
            HStack {
                Text("近场对讲").font(.mono(base * 0.030))
                    .foregroundColor(NV.dim)
                Spacer()
                Text("\(m.peers.count) 人在线").font(.mono(base * 0.030))
                    .foregroundColor(NV.dim)
            }
            Text("本机 \(m.myName)   [\(m.transport.rawValue)]")
                .font(.mono(base * 0.034, .semibold))
                .foregroundColor(NV.green)
                .lineLimit(1)
                .minimumScaleFactor(0.6)
            Text(m.status)
                .font(.mono(base * 0.032))
                .foregroundColor(m.connected ? NV.green : NV.dim)
                .lineLimit(2)
            if !m.peers.isEmpty {
                Text(m.peers.prefix(3).map { $0.name }.joined(separator: "、"))
                    .font(.mono(base * 0.028))
                    .foregroundColor(NV.dim)
                    .lineLimit(1)
            }
        }
    }

    private func center(base: CGFloat, width: CGFloat) -> some View {
        VStack(spacing: base * 0.02) {
            if let spk = m.speakingName {
                Text("◀ \(spk) 说话中")
                    .font(.mono(base * 0.060))
                    .foregroundColor(NV.green)
                    .lineLimit(1)
                    .minimumScaleFactor(0.5)
            }
            Text(m.micOn ? "正在说话" : (m.connected ? "待机" : "等待连接"))
                .font(.mono(base * 0.115, .bold))
                .foregroundColor(NV.green)
                .lineLimit(1)
                .minimumScaleFactor(0.5)
            Text(m.micOn ? "再点一次关麦"
                 : (m.connected ? "点下方按钮开麦"
                    : (m.transport == .lan ? "连上同一 Wi-Fi 后自动出现" : "正在建立直连…")))
                .font(.mono(base * 0.032))
                .foregroundColor(NV.dim)
                .lineLimit(2)
                .multilineTextAlignment(.center)
        }
        .frame(maxWidth: .infinity)
        .overlay(alignment: .bottom) {
            if !m.hint.isEmpty && Date() < m.hintUntil {
                Text(m.hint)
                    .font(.mono(base * 0.030))
                    .foregroundColor(NV.green)
                    .offset(y: base * 0.10)
            }
        }
    }

    private func controls(base: CGFloat) -> some View {
        VStack(spacing: base * 0.018) {
            Button {
                m.toggleMic()
            } label: {
                Text(m.micOn ? "关 麦" : "开 麦")
                    .font(.mono(base * 0.055, .bold))
                    .frame(maxWidth: .infinity)
                    .frame(height: max(52, base * 0.11))
                    .foregroundColor(m.micOn ? .black : NV.green)
                    .background(
                        RoundedRectangle(cornerRadius: 14)
                            .fill(m.micOn ? NV.green : NV.faint)
                    )
                    .overlay(
                        RoundedRectangle(cornerRadius: 14).stroke(NV.green, lineWidth: 1.5)
                    )
            }

            HStack(spacing: base * 0.02) {
                ForEach(NvTransport.allCases) { t in
                    Button {
                        m.setTransport(t)
                    } label: {
                        Text(t.rawValue)
                            .font(.mono(base * 0.032))
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, base * 0.018)
                            .foregroundColor(m.transport == t ? NV.green : NV.dim)
                            .background(
                                RoundedRectangle(cornerRadius: 9)
                                    .fill(m.transport == t ? NV.green.opacity(0.18) : Color.clear)
                            )
                            .overlay(
                                RoundedRectangle(cornerRadius: 9)
                                    .stroke(m.transport == t ? NV.green : NV.dim, lineWidth: 1)
                            )
                    }
                }
                Button {
                    draftName = m.myName
                    showRename = true
                } label: {
                    Text("改名")
                        .font(.mono(base * 0.032))
                        .padding(.horizontal, base * 0.045)
                        .padding(.vertical, base * 0.018)
                        .foregroundColor(NV.dim)
                        .overlay(
                            RoundedRectangle(cornerRadius: 9).stroke(NV.dim, lineWidth: 1)
                        )
                }
            }

            Text("\(m.transport.hint)    ·    半双工：自己说话时不放音")
                .font(.mono(base * 0.026))
                .foregroundColor(NV.dim)
                .lineLimit(1)
                .minimumScaleFactor(0.6)
        }
    }

    private var renameSheet: some View {
        NavigationView {
            Form {
                Section(header: Text("我的名字（最多 20 字）")) {
                    TextField("名字", text: $draftName)
                        .autocorrectionDisabled(true)
                }
            }
            .navigationTitle("改名")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("取消") { showRename = false }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("保存") {
                        m.rename(draftName)
                        showRename = false
                    }
                }
            }
        }
    }
}
