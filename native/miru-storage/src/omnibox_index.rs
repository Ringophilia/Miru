// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0

use std::cmp::Reverse;
use std::collections::{BinaryHeap, HashMap};
use std::sync::RwLock;

use serde::{Deserialize, Serialize};

use crate::inline_domain::{
    extract_typed_scheme_and_prefix, match_authority, parse_http_authority, InlineDomainMatch,
    ParsedHttpAuthority,
};
use crate::trigram::TrigramIndex;

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct HistoryRecord {
    pub url: String,
    pub title: String,
    pub last_visited: i64,
    pub visit_count: i32,
}

#[derive(Debug, Clone)]
struct IndexedEntry {
    record: HistoryRecord,
    url_lower: String,
    title_lower: String,
    authority: Option<ParsedHttpAuthority>,
}

impl IndexedEntry {
    fn from_record(record: HistoryRecord) -> Self {
        let authority = parse_http_authority(&record.url);
        let url_lower = record.url.to_lowercase();
        let title_lower = record.title.to_lowercase();
        Self { record, url_lower, title_lower, authority }
    }

    fn matches(&self, needle: &str) -> bool {
        needle.is_empty() || self.url_lower.contains(needle) || self.title_lower.contains(needle)
    }

    fn matches_host_prefix(&self, prefix: &str) -> bool {
        !prefix.is_empty()
            && self.authority.as_ref().is_some_and(|a| {
                a.host_lower.starts_with(prefix)
                    || a.host_lower.strip_prefix("www.").is_some_and(|host| host.starts_with(prefix))
            })
    }
}

#[derive(Default)]
struct IndexState {
    slots: Vec<Option<IndexedEntry>>,
    url_to_slot: HashMap<String, u32>,
    /// Live slot IDs maintained in descending `last_visited` order.
    recent_order: Vec<u32>,
    trigrams: TrigramIndex,
    dead_slots: usize,
}

impl IndexState {
    fn rebuild(&mut self, mut records: Vec<HistoryRecord>) {
        records.sort_by_key(|r| Reverse(r.last_visited));
        self.slots.clear();
        self.url_to_slot.clear();
        self.recent_order.clear();
        self.trigrams.clear();
        self.dead_slots = 0;

        self.slots.reserve(records.len());
        self.url_to_slot.reserve(records.len());
        self.recent_order.reserve(records.len());

        for record in records {
            if self.url_to_slot.contains_key(&record.url) {
                continue;
            }
            let slot_id = self.slots.len() as u32;
            let entry = IndexedEntry::from_record(record);
            self.trigrams.add_document(slot_id, &entry.url_lower, &entry.title_lower);
            self.url_to_slot.insert(entry.record.url.clone(), slot_id);
            self.recent_order.push(slot_id);
            self.slots.push(Some(entry));
        }
    }

    fn update_title(&mut self, slot_id: u32, title: &str) {
        let Some(entry) = self.slots[slot_id as usize].as_mut() else { return };
        if entry.record.title == title {
            return;
        }
        let lower = title.to_lowercase();
        self.trigrams.replace_title(slot_id, &entry.url_lower, &entry.title_lower, &lower);
        entry.record.title = title.to_owned();
        entry.title_lower = lower;
    }

    fn insert_recent(&mut self, slot_id: u32, last_visited: i64) {
        let pos = self.recent_order.partition_point(|&id| {
            self.slots[id as usize].as_ref().is_some_and(|e| e.record.last_visited >= last_visited)
        });
        self.recent_order.insert(pos, slot_id);
    }

    fn maybe_compact(&mut self) {
        if self.dead_slots >= 256 && self.dead_slots * 2 > self.slots.len() {
            let live: Vec<HistoryRecord> = self
                .recent_order
                .iter()
                .filter_map(|&id| self.slots[id as usize].as_ref().map(|e| e.record.clone()))
                .collect();
            self.rebuild(live);
        }
    }
}

/// Thread-safe in-memory inverted n-gram index for omnibox completion & ranked history search.
#[derive(Default)]
pub struct OmniboxIndex {
    state: RwLock<IndexState>,
}

impl OmniboxIndex {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn replace_history(&self, records: Vec<HistoryRecord>) {
        if let Ok(mut guard) = self.state.write() {
            guard.rebuild(records);
        }
    }

    pub fn record_visit(&self, url: &str, title: &str, now: i64) {
        let Ok(mut guard) = self.state.write() else { return };
        if let Some(&slot_id) = guard.url_to_slot.get(url) {
            if !title.is_empty() {
                guard.update_title(slot_id, title);
            }
            let idx = slot_id as usize;
            if let Some(entry) = guard.slots[idx].as_mut() {
                entry.record.last_visited = now;
                entry.record.visit_count = entry.record.visit_count.saturating_add(1);
                if guard.recent_order.first() == Some(&slot_id)
                    && guard.recent_order.get(1).is_none_or(|&id| {
                        guard.slots[id as usize].as_ref().is_some_and(|e| e.record.last_visited < now)
                    })
                {
                    return;
                }
                if let Some(pos) = guard.recent_order.iter().position(|&id| id == slot_id) {
                    guard.recent_order.remove(pos);
                }
                guard.insert_recent(slot_id, now);
            }
            return;
        }
        let slot_id = guard.slots.len() as u32;
        let entry = IndexedEntry::from_record(HistoryRecord {
            url: url.to_owned(),
            title: title.to_owned(),
            last_visited: now,
            visit_count: 1,
        });
        guard.trigrams.add_document(slot_id, &entry.url_lower, &entry.title_lower);
        guard.url_to_slot.insert(entry.record.url.clone(), slot_id);
        guard.slots.push(Some(entry));
        guard.insert_recent(slot_id, now);
    }

    pub fn update_title(&self, url: &str, title: &str) {
        let Ok(mut guard) = self.state.write() else { return };
        let Some(&slot_id) = guard.url_to_slot.get(url) else { return };
        guard.update_title(slot_id, title);
    }

    pub fn delete_url(&self, url: &str) {
        let Ok(mut guard) = self.state.write() else { return };
        let Some(slot_id) = guard.url_to_slot.remove(url) else { return };
        if guard.slots[slot_id as usize].take().is_some() {
            guard.dead_slots += 1;
        }
        guard.recent_order.retain(|&id| id != slot_id);
        guard.maybe_compact();
    }

    pub fn clear_since(&self, since: i64) {
        let Ok(mut guard) = self.state.write() else { return };
        if since <= 0 {
            // Clearing a long history should also release the backing allocations.
            *guard = IndexState::default();
            return;
        }
        let mut keep_recent = Vec::with_capacity(guard.recent_order.len());
        let recent = std::mem::take(&mut guard.recent_order);
        for slot_id in recent {
            let remove =
                guard.slots[slot_id as usize].as_ref().is_some_and(|e| e.record.last_visited >= since);
            if remove {
                if let Some(removed) = guard.slots[slot_id as usize].take() {
                    guard.url_to_slot.remove(&removed.record.url);
                    guard.dead_slots += 1;
                }
            } else {
                keep_recent.push(slot_id);
            }
        }
        guard.recent_order = keep_recent;
        guard.maybe_compact();
    }

    /// Inserts entries with SQLite `CONFLICT_IGNORE` semantics (existing URLs remain unchanged).
    pub fn restore_entries(&self, records: Vec<HistoryRecord>) {
        let Ok(mut guard) = self.state.write() else { return };
        let batch = records.len() > 1;
        let mut needs_sort = false;
        for record in records {
            if guard.url_to_slot.contains_key(&record.url) {
                continue;
            }
            let slot_id = guard.slots.len() as u32;
            let last_visited = record.last_visited;
            let entry = IndexedEntry::from_record(record);
            guard.trigrams.add_document(slot_id, &entry.url_lower, &entry.title_lower);
            guard.url_to_slot.insert(entry.record.url.clone(), slot_id);
            guard.slots.push(Some(entry));
            if batch {
                // SQLite feeds a cold index in descending pages. Such pages
                // can be appended without sorting all previously loaded rows.
                if let Some(&last) = guard.recent_order.last() {
                    needs_sort |= guard.slots[last as usize]
                        .as_ref()
                        .is_some_and(|e| e.record.last_visited < last_visited);
                }
                guard.recent_order.push(slot_id);
            } else {
                guard.insert_recent(slot_id, last_visited);
            }
        }
        if needs_sort {
            // Undoing a clear can restore thousands of rows. Sort once instead of
            // shifting the entire live list for every insertion. Ties stay stable.
            let state = &mut *guard;
            state
                .recent_order
                .sort_by_key(|&id| Reverse(state.slots[id as usize].as_ref().map(|e| e.record.last_visited)));
        }
    }

    pub fn complete_domain(&self, input: &str) -> Option<InlineDomainMatch> {
        let (scheme, prefix) = extract_typed_scheme_and_prefix(input)?;
        let guard = self.state.read().ok()?;
        for &slot_id in &guard.recent_order {
            let Some(entry) = guard.slots[slot_id as usize].as_ref() else { continue };
            let Some(parsed) = entry.authority.as_ref() else { continue };
            if let Some(matched) = match_authority(scheme, prefix, parsed) {
                return Some(matched);
            }
        }
        None
    }

    /// Chronological search ordered by `last_visited DESC` (matching `BrowsingLibrary.History.search`).
    pub fn search(&self, query: &str, limit: usize) -> Vec<HistoryRecord> {
        if limit == 0 {
            return Vec::new();
        }
        let Ok(guard) = self.state.read() else { return Vec::new() };
        let needle = query.trim().to_lowercase();
        let candidates = guard.trigrams.candidate_docs(&needle);
        // Short and common queries can stop as soon as the visible page is full.
        // Sparse postings are cheaper to scan and order independently.
        if let Some(ids) = candidates.filter(|ids| ids.len() < guard.recent_order.len() / 4) {
            let mut hits: Vec<_> = ids
                .iter()
                .filter_map(|&id| guard.slots[id as usize].as_ref())
                .filter(|entry| entry.matches(&needle))
                .map(|entry| &entry.record)
                .collect();
            hits.sort_by_key(|r| Reverse(r.last_visited));
            return hits.into_iter().take(limit).cloned().collect();
        }
        guard
            .recent_order
            .iter()
            .filter_map(|&id| guard.slots[id as usize].as_ref())
            .filter(|entry| entry.matches(&needle))
            .take(limit)
            .map(|entry| entry.record.clone())
            .collect()
    }

    pub fn suggest(&self, query: &str, limit: usize) -> Vec<HistoryRecord> {
        if limit == 0 {
            return Vec::new();
        }
        let Ok(guard) = self.state.read() else { return Vec::new() };
        let needle = query.trim().to_lowercase();
        let host_prefix = strip_host_prefix(&needle);
        let ids = guard.trigrams.candidate_docs(&needle).unwrap_or(&guard.recent_order);
        // The least useful visible result is at the root. Preserve the original
        // order for tied scores without allocating and sorting every match.
        let mut best = BinaryHeap::with_capacity(limit.min(ids.len()));
        for (position, &id) in ids.iter().enumerate() {
            let Some(entry) = guard.slots[id as usize].as_ref() else { continue };
            if !entry.matches(&needle) {
                continue;
            }
            let rank = Reverse((
                entry.matches_host_prefix(host_prefix),
                entry.record.visit_count,
                entry.record.last_visited,
                Reverse(position),
                id,
            ));
            if best.len() < limit {
                best.push(rank);
            } else if best.peek().is_some_and(|worst| rank < *worst) {
                *best.peek_mut().unwrap() = rank;
            }
        }
        best.into_sorted_vec()
            .into_iter()
            .filter_map(|Reverse((_, _, _, _, id))| guard.slots[id as usize].as_ref())
            .map(|entry| entry.record.clone())
            .collect()
    }
}

fn strip_host_prefix(lower: &str) -> &str {
    let no_scheme = lower.strip_prefix("https://").or_else(|| lower.strip_prefix("http://")).unwrap_or(lower);
    no_scheme.strip_prefix("www.").unwrap_or(no_scheme)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::Instant;

    #[test]
    fn revisits_and_title_changes_keep_each_posting_sorted_and_unique() {
        let index = OmniboxIndex::new();
        let a = "https://one.example/";
        let b = "https://two.example/";
        index.record_visit(a, "old", 1);
        index.record_visit(b, "共享标题", 2);
        index.update_title(a, "共享标题");
        assert_eq!(index.search("共享标题", 10).len(), 2);
        for now in 3..10 {
            index.record_visit(a, "", now);
            index.update_title(b, "共享标题");
        }
        let hits = index.suggest("共享", 10);
        assert_eq!(hits.iter().map(|r| r.url.as_str()).collect::<Vec<_>>(), [a, b]);
        assert_eq!(hits[0].visit_count, 8);
        assert_eq!(index.search("example", 10).len(), 2);
        index.update_title(a, "example");
        index.update_title(a, "new");
        assert_eq!(index.search("example", 10).len(), 2);
        assert_eq!(index.search("共享", 10).single_title(), "共享标题");
    }

    #[test]
    fn limited_results_keep_ranking_and_tie_order_after_bulk_restore() {
        let index = OmniboxIndex::new();
        let records: Vec<_> = (0..500)
            .map(|i| HistoryRecord {
                url: format!("https://site{i}.example/"),
                title: format!("中文标题 {i}"),
                last_visited: (i * 11) % 37,
                visit_count: (i % 13) as i32,
            })
            .collect();
        index.restore_entries(records.clone());
        let mut recent = records.clone();
        recent.sort_by_key(|r| std::cmp::Reverse(r.last_visited));
        let mut ranked = records;
        ranked.sort_by_key(|r| std::cmp::Reverse((r.visit_count, r.last_visited)));
        for limit in [0, 1, 12, 450, 600] {
            for q in ["", "s", "site", "中文", "标题"] {
                assert_eq!(index.search(q, limit), recent[..limit.min(recent.len())], "{q}");
                assert_eq!(index.suggest(q, limit), ranked[..limit.min(ranked.len())], "{q}");
            }
        }
    }

    #[test]
    fn ranks_prefix_hosts_and_supports_cjk_and_wildcard_literals() {
        let index = OmniboxIndex::new();
        index.replace_history(vec![
            HistoryRecord {
                url: "https://search.example/q?v=git".to_owned(),
                title: "Web Search".to_owned(),
                last_visited: 300,
                visit_count: 20,
            },
            HistoryRecord {
                url: "https://github.com/miru".to_owned(),
                title: "Miru Repo".to_owned(),
                last_visited: 200,
                visit_count: 5,
            },
            HistoryRecord {
                url: "https://zh.wikipedia.org/wiki/浏览器".to_owned(),
                title: "开源浏览器".to_owned(),
                last_visited: 400,
                visit_count: 3,
            },
            HistoryRecord {
                url: "https://a.test/100%25".to_owned(),
                title: "Literal Percent".to_owned(),
                last_visited: 500,
                visit_count: 1,
            },
        ]);
        let git_hits = index.suggest("git", 3);
        assert_eq!(git_hits[0].url, "https://github.com/miru");
        let cjk_hits = index.suggest("浏览器", 3);
        assert_eq!(cjk_hits.len(), 1);
        assert_eq!(cjk_hits[0].title, "开源浏览器");
        assert_eq!(
            index.search("%", 5).iter().map(|r| r.url.as_str()).collect::<Vec<_>>(),
            vec!["https://a.test/100%25"]
        );
        assert!(index.search("_", 5).is_empty());
    }

    #[test]
    fn supports_title_update_delete_clear_and_conflict_ignore_restore() {
        let index = OmniboxIndex::new();
        index.record_visit("https://a.test/", "", 1_000);
        index.record_visit("https://b.test/", "Beta", 2_000);
        index.update_title("https://a.test/", "Alpha Updated");
        assert_eq!(index.search("Alpha", 5).len(), 1);

        let removed = index.search("a.test", 5);
        index.delete_url("https://a.test/");
        assert!(index.search("Alpha", 5).is_empty());

        index.restore_entries(vec![
            removed[0].clone(),
            HistoryRecord {
                url: "https://b.test/".to_owned(),
                title: "Duplicate".to_owned(),
                last_visited: 9999,
                visit_count: 99,
            },
        ]);
        assert_eq!(index.search("b.test", 5).single_title(), "Beta");
        assert_eq!(index.search("", 10).len(), 2);

        index.clear_since(1_500);
        assert_eq!(
            index.search("", 10).into_iter().map(|r| r.url).collect::<Vec<_>>(),
            vec!["https://a.test/"]
        );
    }

    #[test]
    fn trigram_index_queries_10000_entries_quickly() {
        let index = OmniboxIndex::new();
        let records: Vec<HistoryRecord> = (0..10_000)
            .map(|i| HistoryRecord {
                url: format!("https://site{i}.example.org/page/{i}"),
                title: format!("Site {i} Title"),
                last_visited: i as i64,
                visit_count: i % 7 + 1,
            })
            .collect();
        index.replace_history(records);
        index.record_visit("https://rust-lang.org/learn", "Rust Learn", 99_999);

        let start = Instant::now();
        let domain = index.complete_domain("rust");
        let hits = index.suggest("site9499", 5);
        let search_hits = index.search("site9499", 5);
        let elapsed = start.elapsed();

        assert_eq!(domain.map(|d| d.url), Some("https://rust-lang.org".to_owned()));
        assert_eq!(hits.first().map(|h| h.url.as_str()), Some("https://site9499.example.org/page/9499"));
        assert_eq!(search_hits.len(), 1);
        assert!(elapsed.as_millis() < 50, "too slow: {:?}", elapsed);
    }

    trait SingleTitle {
        fn single_title(self) -> String;
    }

    impl SingleTitle for Vec<HistoryRecord> {
        fn single_title(mut self) -> String {
            assert_eq!(self.len(), 1);
            self.remove(0).title
        }
    }
}
