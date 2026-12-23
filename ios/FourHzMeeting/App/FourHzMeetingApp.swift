import SwiftUI

@main
struct FourHzMeetingApp: App {
    @State private var app = AppModel()
    @Environment(\.scenePhase) private var phase

    var body: some Scene {
        WindowGroup {
            RootView()
                .environment(app)
                .environment(app.settings)
                .tint(Palette.brand)
        }
        .onChange(of: phase) { _, now in app.controller.setForeground(now == .active) }
    }
}
