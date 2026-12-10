//! In-memory diagnostic log ring buffer and panic hook shared across Rust and Android UI.

use std::collections::VecDeque;
use std::sync::{Mutex, Once, OnceLock};
use std::time::{SystemTime, UNIX_EPOCH};

use log::{Level, LevelFilter, Log, Metadata, Record};

use crate::models::{LogEntryDto, LogLevel};

const MAX_ENTRIES: usize = 400;

static BUFFER: OnceLock<Mutex<VecDeque<LogEntryDto>>> = OnceLock::new();
static LOGGER: OnceLock<RingLogger> = OnceLock::new();
static INSTALLED: Once = Once::new();

fn buffer() -> &'static Mutex<VecDeque<LogEntryDto>> {
    BUFFER.get_or_init(|| Mutex::new(VecDeque::with_capacity(MAX_ENTRIES)))
}

fn now_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map_or(0, |d| u64::try_from(d.as_millis()).unwrap_or(u64::MAX))
}

/// Installs the global logger (forwarding to Android logcat on Android) and panic hook once.
pub fn install() {
    INSTALLED.call_once(|| {
        let prev_hook = std::panic::take_hook();
        std::panic::set_hook(Box::new(move |info| {
            let location = info
                .location()
                .map(|loc| format!("{}:{}:{}", loc.file(), loc.line(), loc.column()))
                .unwrap_or_else(|| "unknown".to_owned());
            let payload = if let Some(s) = info.payload().downcast_ref::<&str>() {
                (*s).to_owned()
            } else if let Some(s) = info.payload().downcast_ref::<String>() {
                s.clone()
            } else {
                "panic".to_owned()
            };
            record(LogLevel::Error, "panic", format!("{location}: {payload}"));
            prev_hook(info);
        }));

        let logger = LOGGER.get_or_init(|| RingLogger {
            #[cfg(target_os = "android")]
            inner: android_logger::AndroidLogger::new(
                android_logger::Config::default()
                    .with_max_level(LevelFilter::Info)
                    .with_tag("SonoraCore"),
            ),
        });
        if log::set_logger(logger).is_ok() {
            log::set_max_level(LevelFilter::Info);
        }
    });
}

/// Appends one entry to the diagnostic ring buffer.
pub fn record(level: LogLevel, tag: &str, message: impl Into<String>) {
    let entry = LogEntryDto {
        timestamp_ms: now_ms(),
        level,
        tag: tag.to_owned(),
        message: message.into(),
    };
    let mut guard = buffer()
        .lock()
        .unwrap_or_else(std::sync::PoisonError::into_inner);
    if guard.len() >= MAX_ENTRIES {
        guard.pop_front();
    }
    guard.push_back(entry);
}

/// Returns all captured log entries in chronological order.
pub fn snapshot() -> Vec<LogEntryDto> {
    buffer()
        .lock()
        .unwrap_or_else(std::sync::PoisonError::into_inner)
        .iter()
        .cloned()
        .collect()
}

/// Clears all captured log entries.
pub fn clear() {
    buffer()
        .lock()
        .unwrap_or_else(std::sync::PoisonError::into_inner)
        .clear();
}

struct RingLogger {
    #[cfg(target_os = "android")]
    inner: android_logger::AndroidLogger,
}

impl Log for RingLogger {
    fn enabled(&self, metadata: &Metadata<'_>) -> bool {
        metadata.level() <= Level::Info
    }

    fn log(&self, record_item: &Record<'_>) {
        #[cfg(target_os = "android")]
        self.inner.log(record_item);

        if !self.enabled(record_item.metadata()) {
            return;
        }
        let level = match record_item.level() {
            Level::Error => LogLevel::Error,
            Level::Warn => LogLevel::Warn,
            Level::Info | Level::Debug | Level::Trace => LogLevel::Info,
        };
        let target = record_item.target();
        // Keep the ring buffer focused on errors, warnings, and sonora/playback/provider info.
        let keep_info = target.starts_with("sonora")
            || target.starts_with("sound")
            || target.starts_with("engine")
            || target.starts_with("spotify")
            || target.starts_with("youtube")
            || target.starts_with("local");
        if matches!(level, LogLevel::Error | LogLevel::Warn) || keep_info {
            record(level, target, format!("{}", record_item.args()));
        }
    }

    fn flush(&self) {
        #[cfg(target_os = "android")]
        self.inner.flush();
    }
}
