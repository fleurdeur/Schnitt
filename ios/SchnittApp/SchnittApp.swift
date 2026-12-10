import SwiftUI

// Schnitt iOS shell.
//
// This is the first real iOS target: a themed SwiftUI app (Schnitt green on
// the app's dark ink) that the unsigned-IPA workflow can archive on a free
// macOS runner. The editor itself is the port described in docs/IOS.md -
// AVFoundation media, a SwiftUI/Compose UI and the native engine built for
// arm64 iOS - and lands feature by feature behind this shell.
@main
struct SchnittApp: App {
    var body: some Scene {
        WindowGroup {
            SchnittShell()
        }
    }
}

private let schnittGreen = Color(red: 0.35, green: 0.85, blue: 0.55)
private let schnittInk = Color(red: 0.04, green: 0.07, blue: 0.05)

struct SchnittShell: View {
    var body: some View {
        ZStack {
            schnittInk.ignoresSafeArea()
            VStack(spacing: 16) {
                Image(systemName: "scissors")
                    .font(.system(size: 44, weight: .semibold))
                    .foregroundColor(schnittGreen)
                Text("Schnitt")
                    .font(.system(size: 40, weight: .bold, design: .rounded))
                    .foregroundColor(.white)
                Text("iOS shell · \(Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "dev")")
                    .font(.footnote)
                    .foregroundColor(.gray)
                Text("The editor port is in progress - see docs/IOS.md.")
                    .font(.caption2)
                    .foregroundColor(.gray.opacity(0.8))
                    .multilineTextAlignment(.center)
                    .padding(.horizontal, 32)
            }
        }
    }
}
