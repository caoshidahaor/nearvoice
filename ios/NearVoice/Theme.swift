import SwiftUI

/// 统一配色：黑底 + 荧光绿，跟安卓版一致
enum NV {
    static let green = Color(red: 0.0, green: 1.0, blue: 0.40)
    static let dim = Color(red: 0.0, green: 1.0, blue: 0.40).opacity(0.55)
    static let faint = Color(red: 0.0, green: 1.0, blue: 0.40).opacity(0.22)
    static let bg = Color.black
}

extension Font {
    static func mono(_ size: CGFloat, _ weight: Font.Weight = .regular) -> Font {
        .system(size: size, weight: weight, design: .monospaced)
    }
}

/// 卡片式容器：手机上占满宽，iPad 上居中限宽
struct NVCard<Content: View>: View {
    let content: Content
    init(@ViewBuilder _ content: () -> Content) { self.content = content() }

    var body: some View {
        GeometryReader { geo in
            let wide = geo.size.width > 700
            let w = min(geo.size.width - 32, wide ? 620 : 9999)
            HStack {
                Spacer(minLength: 0)
                VStack(spacing: 0) { content }
                    .frame(width: w)
                Spacer(minLength: 0)
            }
        }
    }
}
