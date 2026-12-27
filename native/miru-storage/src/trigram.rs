// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0

use std::collections::HashMap;
use std::hash::Hash;

/// URL and title share sorted, unique postings. Single non-ASCII characters also
/// have postings, so even a short CJK query can use the index.
#[derive(Default)]
pub(crate) struct TrigramIndex {
    trigrams: HashMap<[char; 3], Vec<u32>>,
    non_ascii: HashMap<char, Vec<u32>>,
}

fn trigrams(text: &str) -> impl Iterator<Item = [char; 3]> + '_ {
    let mut window = ['\0'; 3];
    text.chars()
        .map(move |ch| {
            window = [window[1], window[2], ch];
            window
        })
        .skip(2)
}

impl TrigramIndex {
    pub fn clear(&mut self) {
        self.trigrams.clear();
        self.non_ascii.clear();
    }

    pub fn add_document(&mut self, id: u32, url: &str, title: &str) {
        for text in [url, title] {
            for tri in trigrams(text) {
                insert(self.trigrams.entry(tri).or_default(), id);
            }
            if !text.is_ascii() {
                for ch in text.chars().filter(|ch| !ch.is_ascii()) {
                    insert(self.non_ascii.entry(ch).or_default(), id);
                }
            }
        }
    }

    pub fn replace_title(&mut self, id: u32, url: &str, old: &str, new: &str) {
        if old == new {
            return;
        }
        for tri in trigrams(old) {
            remove(&mut self.trigrams, tri, id);
        }
        for ch in old.chars().filter(|ch| !ch.is_ascii()) {
            remove(&mut self.non_ascii, ch, id);
        }
        // A removed title gram may also occur in the URL.
        self.add_document(id, url, new);
    }

    /// The rarest required gram is a superset of all exact matches. Borrow it
    /// without copying or intersecting long posting lists on every keystroke.
    /// The caller checks the full substring against the current URL and title.
    pub fn candidate_docs(&self, needle: &str) -> Option<&[u32]> {
        let mut shortest: Option<&[u32]> = None;
        let grams = trigrams(needle).map(|tri| self.trigrams.get(&tri));
        let chars = needle.chars().filter(|ch| !ch.is_ascii()).map(|ch| self.non_ascii.get(&ch));
        for list in grams.chain(chars) {
            let Some(list) = list else { return Some(&[]) };
            if shortest.is_none_or(|best| list.len() < best.len()) {
                shortest = Some(list);
            }
        }
        shortest
    }
}

fn insert(ids: &mut Vec<u32>, id: u32) {
    // New documents arrive in slot order. A title edit can target any slot.
    match ids.last() {
        Some(&last) if last == id => {}
        Some(&last) if last > id => {
            if let Err(pos) = ids.binary_search(&id) {
                ids.insert(pos, id);
            }
        }
        _ => ids.push(id),
    }
}

fn remove<K: Hash + Eq>(map: &mut HashMap<K, Vec<u32>>, key: K, id: u32) {
    if let Some(ids) = map.get_mut(&key) {
        if let Ok(pos) = ids.binary_search(&id) {
            ids.remove(pos);
            if ids.is_empty() {
                map.remove(&key);
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn changing_titles_prunes_old_keys_and_preserves_shared_url_grams() {
        let mut index = TrigramIndex::default();
        for id in 0..3 {
            index.add_document(id, "one", "oneone");
        }
        index.replace_title(1, "one", "oneone", "新网址");
        index.replace_title(1, "one", "新网址", "one");
        assert_eq!(index.candidate_docs("one"), Some(&[0, 1, 2][..]));
        assert_eq!(index.candidate_docs("新"), Some(&[][..]));
        assert!(!index.trigrams.contains_key(&['新', '网', '址']));
        assert_eq!(index.candidate_docs("on"), None);
    }
}
