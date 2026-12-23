import SwiftUI

/// 跨会议搜索：搜文字 → 打开会议、定位到这句并只播这一句。
struct SearchView: View {
    @Environment(AppModel.self) private var app
    let open: (Route) -> Void
    @State private var query = ""
    @State private var meetings: [Meeting] = []
    @FocusState private var focused: Bool

    var body: some View {
        let results = TranscriptSearch.search(meetings, query)
        List {
            if query.trimmingCharacters(in: .whitespaces).isEmpty {
                Text("输入说过的词，找到是哪场会、谁说的，点一下直接听这一句。")
                    .font(.subheadline).foregroundStyle(Palette.muted).listRowBackground(Color.clear)
            } else if results.isEmpty {
                ContentUnavailableView("没有找到「\(query)」", systemImage: "magnifyingglass", description: Text("换个词试试，或少输几个字"))
                    .listRowBackground(Color.clear)
            }
            ForEach(results, id: \.meeting.id) { r in
                Section {
                    ForEach(r.hits.prefix(20), id: \.line) { hit in
                        let line = r.meeting.lines[hit.line]
                        Button { open(.detail(id: r.meeting.id, line: hit.line, query: query)) } label: {
                            VStack(alignment: .leading, spacing: 4) {
                                HStack(spacing: 6) {
                                    Text(r.meeting.speakerName(line.speakerId)).font(.caption.weight(.semibold))
                                        .foregroundStyle(r.meeting.label(line.speakerId).map(Palette.speaker) ?? Palette.faint)
                                    Text(clockText(line.start)).font(.caption.monospacedDigit()).foregroundStyle(Palette.faint)
                                    Spacer()
                                    Image(systemName: "play.circle").foregroundStyle(Palette.brand).accessibilityHidden(true)
                                }
                                Text(snippet(line.text, hit.ranges[0])).font(.subheadline).foregroundStyle(Palette.ink)
                            }
                        }
                        .accessibilityHint("打开会议并播放这一句")
                    }
                    if r.hits.count > 20 { Text("还有 \(r.hits.count - 20) 处，打开会议后查看").font(.caption).foregroundStyle(Palette.muted) }
                } header: {
                    Text("\(r.meeting.title) · \(r.hits.count) 处")
                }
            }
        }
        .listStyle(.insetGrouped)
        .navigationTitle("搜索")
        .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: "搜索所有会议的文字")
        .onAppear { meetings = app.store.list() }
    }

    private func snippet(_ text: String, _ hit: Range<Int>) -> AttributedString {
        let (s, r) = TranscriptSearch.snippet(text, hit)
        var a = AttributedString(s)
        let start = a.characters.index(a.startIndex, offsetBy: r.lowerBound)
        let end = a.characters.index(start, offsetBy: r.count)
        a[start..<end].backgroundColor = Palette.mark
        return a
    }
}
