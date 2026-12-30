import SwiftUI

struct ConnectView: View {
    let onDone: () -> Void
    @State private var testing = false
    @State private var accountTask: Task<Void, Never>?

    var body: some View {
        GlobalAccountView(working: $testing, job: $accountTask, done: onDone)
        .onDisappear { accountTask?.cancel() }
    }
}
