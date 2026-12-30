/// 按插入顺序保存的字典（同 LinkedHashMap：覆盖已有的键不改变位置）。转写整理依赖这个顺序。
struct Ordered<K: Hashable, V> {
    private(set) var keys: [K] = []
    private var storage: [K: V] = [:]

    var values: [V] { keys.map { storage[$0]! } }
    var count: Int { keys.count }
    var isEmpty: Bool { keys.isEmpty }

    subscript(key: K) -> V? {
        get { storage[key] }
        set {
            if let newValue {
                if storage.updateValue(newValue, forKey: key) == nil { keys.append(key) }
            } else {
                removeValue(forKey: key)
            }
        }
    }

    @discardableResult mutating func removeValue(forKey key: K) -> V? {
        guard let old = storage.removeValue(forKey: key) else { return nil }
        keys.removeAll { $0 == key }
        return old
    }

    mutating func removeAll(where match: (K, V) -> Bool) {
        keys.removeAll { k in
            if match(k, storage[k]!) { storage.removeValue(forKey: k); return true }
            return false
        }
    }

    mutating func removeAll() { keys.removeAll(); storage.removeAll() }

    func contains(_ key: K) -> Bool { storage[key] != nil }

    var entries: [(key: K, value: V)] { keys.map { ($0, storage[$0]!) } }
}

extension Sequence {
    /// 稳定排序（Swift 的 sort 不保证稳定，Kotlin 的 sortedWith 是稳定的）。
    func stableSorted(by less: (Element, Element) -> Bool) -> [Element] {
        enumerated().sorted { a, b in
            if less(a.element, b.element) { return true }
            if less(b.element, a.element) { return false }
            return a.offset < b.offset
        }.map(\.element)
    }

    /// 同 Kotlin groupBy：分组的顺序按每组第一次出现的位置。
    func orderedGroups<K: Hashable>(by key: (Element) -> K) -> [(K, [Element])] {
        var order: [K] = []
        var groups: [K: [Element]] = [:]
        for e in self {
            let k = key(e)
            if groups[k] == nil { order.append(k) }
            groups[k, default: []].append(e)
        }
        return order.map { ($0, groups[$0]!) }
    }
}
