use std::cmp::Ordering;

use crate::model::{Bot, BotStatus, StatusCounts};

/// Ranks bots in widget display order:
/// 1. Status priority: working > awaiting_user > error > idle > done > unknown
/// 2. Most recently updated first (`updated_at` descending)
/// 3. Alphabetical by lowercase name, then id (deterministic tie-breaker)
pub fn rank_bots(bots: &[Bot]) -> Vec<Bot> {
    let mut ranked = bots.to_vec();
    ranked.sort_by(compare_bots);
    ranked
}

pub fn compare_bots(a: &Bot, b: &Bot) -> Ordering {
    a.status
        .priority()
        .cmp(&b.status.priority())
        .then_with(|| b.updated_at.cmp(&a.updated_at))
        .then_with(|| a.name.to_lowercase().cmp(&b.name.to_lowercase()))
        .then_with(|| a.id.cmp(&b.id))
}

pub fn count_statuses(bots: &[Bot]) -> StatusCounts {
    let mut counts = StatusCounts {
        working: 0,
        awaiting_user: 0,
        error: 0,
        idle: 0,
        done: 0,
    };

    for bot in bots {
        match bot.status {
            BotStatus::Working => counts.working += 1,
            BotStatus::AwaitingUser => counts.awaiting_user += 1,
            BotStatus::Error => counts.error += 1,
            BotStatus::Idle => counts.idle += 1,
            BotStatus::Done => counts.done += 1,
            BotStatus::Unknown => {}
        }
    }

    counts
}
