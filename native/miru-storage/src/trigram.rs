// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0

use std::collections::{HashMap, HashSet};

/// Inverted character n-gram index over lowercased history URLs and titles.
/// Every query substring of length >= 3 ASCII chars or containing any non-ASCII char
/// produces a guaranteed superset of matching slot IDs, leaving exact substring verification
/// free of false negatives for punctuation (`%`, `_`), CJK, or punycode.
#[derive(Default)]
pub(crate) struct TrigramIndex {
    trigrams: HashMap<[char; 3], Vec<u32>>,
    non_ascii: HashMap<char, Vec<u32>>,
}

impl TrigramIndex {
    pub fn clear(&mut self) {
        self.trigrams.clear();
        self.non_ascii.clear();
    }

    pub fn add_document(&mut self, doc_id: u32, url_lower: &str, title_lower: &str) {
        let mut seen_tri = HashSet::new();
        let mut seen_non_ascii = HashSet::new();
        for text in [url_lower, title_lower] {
            if text.is_empty() {
                continue;
            }
            let mut prev2: Option<char> = None;
            let mut prev1: Option<char> = None;
            for ch in text.chars() {
                if !ch.is_ascii() && seen_non_ascii.insert(ch) {
                    push_unique(&mut self.non_ascii.entry(ch).or_default(), doc_id);
                }
                if let (Some(a), Some(b)) = (prev2, prev1) {
                    let tri = [a, b, ch];
                    if seen_tri.insert(tri) {
                        push_unique(&mut self.trigrams.entry(tri).or_default(), doc_id);
                    }
                }
                prev2 = prev1;
                prev1 = Some(ch);
            }
        }
    }

    /// Returns `Some(candidates)` narrowed by intersecting n-gram posting lists, or `None` when the
    /// query is too short (1-2 ASCII chars) and callers should scan live entries directly.
    pub fn candidate_docs(&self, needle_lower: &str) -> Option<Vec<u32>> {
        let chars: Vec<char> = needle_lower.chars().collect();
        let mut lists: Vec<&[u32]> = Vec::new();
        for &ch in &chars {
            if !ch.is_ascii() {
                match self.non_ascii.get(&ch) {
                    Some(list) if !list.is_empty() => lists.push(list.as_slice()),
                    _ => return Some(Vec::new()),
                }
            }
        }
        for win in chars.windows(3) {
            let tri = [win[0], win[1], win[2]];
            match self.trigrams.get(&tri) {
                Some(list) if !list.is_empty() => lists.push(list.as_slice()),
                _ => return Some(Vec::new()),
            }
        }
        if lists.is_empty() {
            return None;
        }
        lists.sort_unstable_by_key(|list| list.len());
        let mut intersection = lists[0].to_vec();
        for list in &lists[1..] {
            intersection = intersect_sorted(&intersection, list);
            if intersection.is_empty() {
                break;
            }
        }
        Some(intersection)
    }
}

fn push_unique(vec: &mut Vec<u32>, id: u32) {
    if vec.last().copied() != Some(id) {
        vec.push(id);
    }
}

fn intersect_sorted(a: &[u32], b: &[u32]) -> Vec<u32> {
    let mut out = Vec::with_capacity(a.len().min(b.len()));
    let (mut i, mut j) = (0usize, 0usize);
    while i < a.len() && j < b.len() {
        match a[i].cmp(&b[j]) {
            std::cmp::Ordering::Less => i += 1,
            std::cmp::Ordering::Greater => j += 1,
            std::cmp::Ordering::Equal => {
                out.push(a[i]);
                i += 1;
                j += 1;
            }
        }
    }
    out
}
