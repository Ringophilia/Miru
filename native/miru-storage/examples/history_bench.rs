// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0

//! Run with cargo run --release -p miru-storage --example history_bench.
//! Synthetic data only. Timings are for comparing builds on the same host.
use miru_storage::{HistoryRecord, OmniboxIndex};
use std::hint::black_box;
use std::time::Instant;

fn measure<T>(label: &str, iterations: usize, mut run: impl FnMut() -> T) {
    let mut samples = Vec::with_capacity(9);
    for _ in 0..9 {
        let start = Instant::now();
        for _ in 0..iterations {
            black_box(run());
        }
        samples.push(start.elapsed().as_secs_f64() * 1_000_000.0 / iterations as f64);
    }
    samples.sort_by(f64::total_cmp);
    println!("{label:<28} {:>10.2} us/op (median)", samples[4]);
}

fn main() {
    let records: Vec<_> = (0..10_000)
        .map(|i| HistoryRecord {
            url: format!("https://site{i}.example.org/page/{i}"),
            title: format!("浏览器 · Site {i} Title"),
            last_visited: i,
            visit_count: (i % 17 + 1) as i32,
        })
        .collect();
    let index = OmniboxIndex::new();
    measure("build 10,000", 1, || index.replace_history(records.clone()));
    measure("suggest s", 50, || index.suggest("s", 12));
    measure("suggest example", 50, || index.suggest("example", 12));
    measure("suggest site9499", 100, || index.suggest("site9499", 12));
    measure("search 浏览", 50, || index.search("浏览", 500));
    measure("domain miss", 50, || index.complete_domain("missing"));
    measure("revisit same page", 100, || index.record_visit(&records[42].url, "", 20_000));
    measure("restore 10,000", 1, || {
        index.clear_since(0);
        index.restore_entries(records.clone());
    });
    let recent: Vec<_> = records.into_iter().rev().collect();
    measure("index in batches of 512", 1, || {
        let fresh = OmniboxIndex::new();
        for batch in recent.chunks(512) {
            fresh.restore_entries(batch.to_vec());
        }
        fresh
    });
}
