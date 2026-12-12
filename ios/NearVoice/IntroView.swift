import SwiftUI

/// 开场动画：竖线拉起 → 分级日志展开 → 收束 → 扫光 → 进主界面
struct IntroView: View {
    var onFinish: () -> Void

    @State private var lineProgress: CGFloat = 0
    @State private var rows = 0
    @State private var sweepProgress: CGFloat = -0.25
    @State private var showCredit = false

    private let bootLines = [
        "/BOOT NEAR VOICE",
        "局域网 / 直连 双通道",
        "音频引擎 16k",
        "在线状态 40112",
        "麦克风 / 扬声器"
    ]

    var body: some View {
        GeometryReader { geo in
            let w = geo.size.width
            let h = geo.size.height
            let base = min(w, h)
            let railX = base * 0.05
            let left = railX + base * 0.030
            let sweepX = w * sweepProgress

            ZStack(alignment: .topLeading) {
                NV.bg

                Rectangle()
                    .fill(NV.green.opacity(0.22))
                    .frame(width: 1, height: h)
                    .position(x: railX, y: h / 2)

                Rectangle()
                    .fill(NV.green)
                    .frame(width: 1.4, height: h * lineProgress)
                    .position(x: railX, y: h * lineProgress / 2)

                VStack(alignment: .leading, spacing: base * 0.004) {
                    Text("NEAR VOICE")
                        .font(.mono(base * 0.030, .semibold))
                        .foregroundColor(NV.green)
                    Text("近场对讲  v2.0")
                        .font(.mono(base * 0.018))
                        .foregroundColor(NV.dim)
                }
                .padding(.leading, left)
                .padding(.top, base * 0.085)

                VStack(alignment: .leading, spacing: base * 0.052) {
                    ForEach(0..<rows, id: \.self) { i in
                        HStack {
                            Rectangle()
                                .fill(NV.green.opacity(0.8))
                                .frame(width: base * 0.018, height: 1)
                            Text(bootLines[i])
                                .font(.mono(base * 0.024))
                                .foregroundColor(NV.green)
                            Spacer(minLength: base * 0.02)
                            Text("OK")
                                .font(.mono(base * 0.020))
                                .foregroundColor(NV.dim)
                        }
                        .padding(.trailing, base * 0.05)
                        .transition(.opacity)
                    }
                }
                .padding(.leading, left)
                .padding(.top, base * 0.16)

                if sweepProgress > -0.25 {
                    Rectangle()
                        .fill(NV.bg)
                        .frame(width: max(0, w - sweepX), height: h)
                        .offset(x: max(0, sweepX))
                    Rectangle()
                        .fill(NV.green.opacity(0.12))
                        .frame(width: base * 0.035, height: h)
                        .offset(x: max(0, sweepX - base * 0.035))
                    Rectangle()
                        .fill(NV.green)
                        .frame(width: 2, height: h)
                        .offset(x: max(0, sweepX))
                }

                if showCredit {
                    Text("made by：caoshidahaor/张睿达")
                        .font(.mono(base * 0.040))
                        .foregroundColor(NV.green)
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                        .multilineTextAlignment(.center)
                        .transition(.opacity)
                }
            }
            .contentShape(Rectangle())
            .onTapGesture { onFinish() }
        }
        .onAppear(perform: animate)
    }

    private func animate() {
        withAnimation(.easeOut(duration: 1.0).delay(0.10)) { lineProgress = 1 }

        for i in 0..<bootLines.count {
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.70 + Double(i) * 0.26) {
                withAnimation(.easeOut(duration: 0.28)) { rows = i + 1 }
            }
        }

        DispatchQueue.main.asyncAfter(deadline: .now() + 2.40) {
            withAnimation(.easeInOut(duration: 0.95)) { sweepProgress = 1.25 }
        }

        DispatchQueue.main.asyncAfter(deadline: .now() + 3.10) {
            withAnimation(.easeIn(duration: 0.45)) { showCredit = true }
        }

        DispatchQueue.main.asyncAfter(deadline: .now() + 3.90) {
            onFinish()
        }
    }
}
