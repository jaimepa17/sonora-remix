//! In-memory diagnostic log ring buffer and panic hook shared across Rust and Android UI.

use std::collections::VecDeque;
use std::sync::{Mutex, Once, OnceLock};
use std::time::{SystemTime, UNIX_EPOCH};

use log::{Level, LevelFilter, Log, Metadata, Record};

use crate::models::{LogEntryDto, LogLevel};

const MAX_ENTRIES: usize = 1000;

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
            log::set_max_level(LevelFilter::Debug);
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
        metadata.level() <= Level::Debug
    }

    fn log(&self, record_item: &Record<'_>) {
        #[cfg(target_os = "android")]
        if record_item.level() <= Level::Info {
            self.inner.log(record_item);
        }

        if !self.enabled(record_item.metadata()) {
            return;
        }
        let level = match record_item.level() {
            Level::Error => LogLevel::Error,
            Level::Warn => LogLevel::Warn,
            Level::Info | Level::Debug | Level::Trace => LogLevel::Info,
        };
        let target = record_item.target();
        let keep_crate = target.starts_with("sonora")
            || target.starts_with("sound")
            || target.starts_with("engine")
            || target.starts_with("spotify")
            || target.starts_with("youtube")
            || target.starts_with("ytmusic")
            || target.starts_with("local");
        if matches!(level, LogLevel::Error | LogLevel::Warn) || keep_crate {
            let msg = if record_item.level() == Level::Debug {
                format!("[debug] {}", record_item.args())
            } else {
                format!("{}", record_item.args())
            };
            record(level, target, redact_url_queries(&msg));
        }
    }

    fn flush(&self) {
        #[cfg(target_os = "android")]
        self.inner.flush();
    }
}

/// Strips `?query` suffixes from `http://` and `https://` URLs so signed tokens/IPs are not
/// persisted in diagnostic logs.
fn redact_url_queries(input: &str) -> String {
    let mut out = String::with_capacity(input.len());
    let mut rest = input;
    while let Some(pos) = rest.find("https://").or_else(|| rest.find("http://")) {
        out.push_str(&rest[..pos]);
        let url_part = &rest[pos..];
        let end = url_part
            .find(|c: char| c.is_whitespace() || matches!(c, ')' | '"' | '\'' | ','))
            .unwrap_or(url_part.len());
        let url = &url_part[..end];
        if let Some(q) = url.find('?') {
            out.push_str(&url[..q]);
        } else {
            out.push_str(url);
        }
        rest = &url_part[end..];
    }
    out.push_str(rest);
    out
}

#[cfg(test)]
mod tests {
    use super::redact_url_queries;

    #[test]
    fn redacts_signed_url_queries_and_keeps_plain_text() {
        let raw = "cannot reach url (https://rr2.googlevideo.com/videoplayback?sig=abc&ip=1.2.3.4) or https://spclient.wg.spotify.com/search?q=1";
        let redacted = redact_url_queries(raw);
        assert_eq!(
            redacted,
            "cannot reach url (https://rr2.googlevideo.com/videoplayback) or https://spclient.wg.spotify.com/search"
        );
        assert_eq!(redact_url_queries("plain log message"), "plain log message");
    }
}
