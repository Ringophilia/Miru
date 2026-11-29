// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0

pub mod inline_domain;
pub mod omnibox_index;
mod trigram;

pub use inline_domain::{complete_inline_domain, InlineDomainMatch};
pub use omnibox_index::{HistoryRecord, OmniboxIndex};
